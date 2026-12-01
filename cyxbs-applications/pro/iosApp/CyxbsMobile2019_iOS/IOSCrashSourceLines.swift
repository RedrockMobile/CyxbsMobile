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
        /// 表头绑定本次构建的 UUID，并提供后续记录使用的文件名索引。
        private struct Header: Decodable {
            let uuid: String
            let files: [String]
        }

        /// 使用相对于镜像加载地址的半开区间，区间之间的空隙没有业务行号。
        private struct Entry {
            let start: UInt32
            let end: UInt32
            let file: UInt16
            let line: UInt16
        }

        private let files: [String]
        private let entries: [Entry]
        private static let frame = try! NSRegularExpression(
            pattern: #"^\s*(?:at\s+)?\d+\s+.+?\s+(0x[0-9a-fA-F]+)\s+.*$"#
        )

        /// 校验镜像 UUID，解压并还原差值地址；任何无效数据都回退到原始堆栈。
        init?(packed: Data, uuid: String) {
            guard packed.count > 4 else { return nil }
            let length = packed.withUnsafeBytes { Int(UInt32(littleEndian: $0.loadUnaligned(as: UInt32.self))) }
            guard length > 0, length <= 32 * 1024 * 1024 else { return nil }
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
                  header.uuid == uuid else { return nil }
            let first = newline + 1
            guard first < length, (length - first).isMultiple(of: 12) else { return nil }
            // 逐条读取小端定长数据；JSON 头长度不固定，因此记录起点不保证内存对齐。
            let decoded: [Entry]? = raw.withUnsafeBytes { bytes in
                var result: [Entry] = []
                result.reserveCapacity((length - first) / 12)
                var previousEnd: UInt64 = 0
                for offset in stride(from: first, to: length, by: 12) {
                    let gap = UInt32(littleEndian: bytes.loadUnaligned(fromByteOffset: offset, as: UInt32.self))
                    let size = UInt32(littleEndian: bytes.loadUnaligned(fromByteOffset: offset + 4, as: UInt32.self))
                    let file = UInt16(littleEndian: bytes.loadUnaligned(fromByteOffset: offset + 8, as: UInt16.self))
                    let line = UInt16(littleEndian: bytes.loadUnaligned(fromByteOffset: offset + 10, as: UInt16.self))
                    let start = previousEnd + UInt64(gap)
                    previousEnd = start + UInt64(size)
                    guard size > 0, line > 0, Int(file) < header.files.count,
                          previousEnd <= UInt32.max else { return nil }
                    result.append(Entry(start: UInt32(start), end: UInt32(previousEnd), file: file, line: line))
                }
                return result
            }
            guard let decoded else { return nil }
            files = header.files
            entries = decoded
        }

        /// 解析 Kotlin/Native 和 NSException 的原始地址；命中时只追加文件名和行号。
        func annotate(_ stack: String, loadAddress: UInt64) -> String {
            stack.components(separatedBy: "\n").map { frame in
                let range = NSRange(frame.startIndex..<frame.endIndex, in: frame)
                guard let match = Self.frame.firstMatch(in: frame, range: range),
                      let addressRange = Range(match.range(at: 1), in: frame),
                      let address = UInt64(frame[addressRange].dropFirst(2), radix: 16), address >= loadAddress,
                      let entry = find(address - loadAddress) else { return frame }
                return frame + "\n    ↳ \(files[Int(entry.file)]):\(entry.line)"
            }.joined(separator: "\n")
        }

        /// 找最后一个起点不大于指令地址的区间，再校验终点，避免把空隙算在前一行。
        private func find(_ offset: UInt64) -> Entry? {
            var low = 0
            var high = entries.count
            while low < high {
                let mid = (low + high) / 2
                if entries[mid].start <= offset { low = mid + 1 } else { high = mid }
            }
            guard low > 0, offset < entries[low - 1].end else { return nil }
            return entries[low - 1]
        }
    }
}
