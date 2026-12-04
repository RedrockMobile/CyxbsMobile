import Foundation
import MachO
import zlib

/// 为当前应用镜像中的 Kotlin 栈帧追加精确的「文件名:行号」。
enum IOSCrashSourceLines {
    /// Release 的业务代码在主程序中，启用 Xcode Debug Dylib 时则与本 Swift 文件同处调试动态库。
    private static let image: (uuid: String, address: UInt64) = {
        var info = Dl_info()
        guard dladdr(#dsohandle, &info) != 0, let base = info.dli_fbase else { return ("unknown", 0) }
        let address = UInt64(UInt(bitPattern: base))
        let header = base.load(as: mach_header_64.self)
        var offset = MemoryLayout<mach_header_64>.size
        for _ in 0..<header.ncmds {
            let command = base.advanced(by: offset).load(as: load_command.self)
            if command.cmd == LC_UUID {
                let bytes = base.advanced(by: offset).load(as: uuid_command.self).uuid
                return (UUID(uuid: bytes).uuidString, address)
            }
            offset += Int(command.cmdsize)
        }
        return ("unknown", address)
    }()

    static var imageUUID: String { image.uuid }
    static var loadAddress: UInt64 { image.address }

    /// 启动时完成资源读取；异常线程只查询已初始化的不可变表。
    private static let table: Table? = {
        guard let url = Bundle.main.url(forResource: "cyxbs-crash-lines", withExtension: "bin"),
              let packed = try? Data(contentsOf: url) else { return nil }
        return Table(packed: packed, uuid: image.uuid)
    }()

    /// 在安装异常处理器前预加载，避免在崩溃回调中解压。
    static func prepare() { _ = table }

    /// 保留原始堆栈，镜像或指令区间不匹配时原样返回该帧。
    static func annotate(_ stack: String) -> String {
        table?.annotate(stack, loadAddress: image.address) ?? stack
    }

    /// 同一镜像的地址区间互不重叠，字典中的文件名只存一次。
    struct Table {
        /// 表头绑定构建 UUID，并描述后续块索引和各列在解压缓冲区内的布局。
        private struct Header: Decodable {
            let version: Int
            let uuid: String
            let files: [String]
            let unit: UInt64
            let blockCount: Int
            let rowCount: Int
            let columnWidths: [Int]
        }

        private let header: Header
        private let raw: Data
        private let blocksOffset: Int
        private let columns: [Int]
        private static let frame = try! NSRegularExpression(
            pattern: #"^\s*(?:at\s+)?\d+\s+.+?\s+(0x[0-9a-fA-F]+)\s+.*$"#
        )

        /// 校验镜像 UUID 和列布局，直接保留解压缓冲区用于查找。
        init?(packed: Data, uuid: String) {
            guard packed.count > 4 else { return nil }
            let length = packed.withUnsafeBytes { Int(UInt32(littleEndian: $0.loadUnaligned(as: UInt32.self))) }
            guard length > 0 else { return nil }
            var raw = Data(count: length)
            var actualLength = uLongf(length)
            let status = raw.withUnsafeMutableBytes { destination in
                packed.withUnsafeBytes { source in
                    uncompress(destination.bindMemory(to: Bytef.self).baseAddress!, &actualLength,
                               source.bindMemory(to: Bytef.self).baseAddress!.advanced(by: 4), uLong(packed.count - 4))
                }
            }
            guard status == Z_OK, actualLength == length, let newline = raw.firstIndex(of: 10),
                  let header = try? JSONDecoder().decode(Header.self, from: raw.prefix(newline)),
                  header.version == 2, header.uuid == uuid, header.unit == 1 || header.unit == 4,
                  header.columnWidths.count == 4, header.columnWidths.allSatisfy({ (1...4).contains($0) })
            else { return nil }
            let first = newline + 1
            guard header.blockCount >= 0, header.blockCount <= (length - first) / 8,
                  header.rowCount >= header.blockCount, header.rowCount <= length - first,
                  (header.rowCount == 0) == (header.blockCount == 0) else { return nil }
            var offset = first + 8 * header.blockCount
            let columns = header.columnWidths.map { width in
                let start = offset
                offset += header.rowCount * width
                return start
            }
            guard offset == length else { return nil }
            self.header = header
            self.raw = raw
            self.blocksOffset = first
            self.columns = columns
        }

        /// 解析 Kotlin/Native 和 NSException 的原始地址；命中时只追加文件名和行号。
        func annotate(_ stack: String, loadAddress: UInt64) -> String {
            raw.withUnsafeBytes { bytes in
                stack.components(separatedBy: "\n").map { frame in
                    let range = NSRange(frame.startIndex..<frame.endIndex, in: frame)
                    guard let match = Self.frame.firstMatch(in: frame, range: range),
                          let addressRange = Range(match.range(at: 1), in: frame),
                          let address = UInt64(frame[addressRange].dropFirst(2), radix: 16), address >= loadAddress,
                          let (file, line) = find((address - loadAddress) / header.unit, in: bytes)
                    else { return frame }
                    return frame + "\n    ↳ \(header.files[file]):\(line)"
                }.joined(separator: "\n")
            }
        }

        /// 同一列相邻字节平面相隔一整列的记录数，按小端顺序取出指定行的值。
        private func value(_ column: Int, _ row: Int, in bytes: UnsafeRawBufferPointer) -> Int {
            var result = 0
            for byteIndex in 0..<header.columnWidths[column] {
                let offset = columns[column] + byteIndex * header.rowCount + row
                result |= Int(bytes[offset]) << (8 * byteIndex)
            }
            return result
        }

        /// 先二分找包含地址的块，再二分找块内区间。区间间的空隙保留原始栈帧。
        private func find(_ address: UInt64, in bytes: UnsafeRawBufferPointer) -> (file: Int, line: Int)? {
            func word(_ offset: Int) -> Int {
                Int(UInt32(littleEndian: bytes.loadUnaligned(fromByteOffset: offset, as: UInt32.self)))
            }
            var low = 0
            var high = header.blockCount
            while low < high {
                let mid = (low + high) / 2
                if UInt64(word(blocksOffset + mid * 8)) <= address { low = mid + 1 } else { high = mid }
            }
            guard low > 0 else { return nil }
            let blockOffset = blocksOffset + (low - 1) * 8
            let relative = address - UInt64(word(blockOffset))
            let first = word(blockOffset + 4)
            let end = low < header.blockCount ? word(blockOffset + 12) : header.rowCount
            guard first < end, end <= header.rowCount else { return nil }
            low = first
            high = end
            while low < high {
                let mid = (low + high) / 2
                if UInt64(value(0, mid, in: bytes)) <= relative { low = mid + 1 } else { high = mid }
            }
            let row = low - 1
            guard row >= first,
                  relative < UInt64(value(0, row, in: bytes) + value(1, row, in: bytes)) else { return nil }
            let file = value(2, row, in: bytes)
            let line = value(3, row, in: bytes)
            guard file < header.files.count, line > 0 else { return nil }
            return (file, line)
        }
    }
}
