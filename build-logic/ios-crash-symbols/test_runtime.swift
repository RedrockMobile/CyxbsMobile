import Foundation

/// 使用同一版的行号表和真机崩溃报告，检验 Swift 输出与原始堆栈及已知抛错位置。
func verifyReport(tableURL: URL, reportURL: URL) throws {
    let packed = try Data(contentsOf: tableURL)
    let saved = try String(contentsOf: reportURL, encoding: .utf8)
    let lines = saved.components(separatedBy: "\n")
    let uuid = lines.first { $0.hasPrefix("主程序UUID：") }!.dropFirst("主程序UUID：".count)
    let address = lines.first { $0.hasPrefix("主程序加载地址：0x") }!.dropFirst("主程序加载地址：0x".count)
    let loadAddress = UInt64(address, radix: 16)!
    let stack = lines.filter { !$0.hasPrefix("    ↳") }.joined(separator: "\n")
    let table = IOSCrashSourceLines.Table(packed: packed, uuid: String(uuid))!
    let annotated = table.annotate(stack, loadAddress: loadAddress).components(separatedBy: "\n")
    let firstFrame = annotated.firstIndex { $0.contains("at 0 ") }!
    precondition(annotated[firstFrame + 1] == "    ↳ MobileHomePage.kt:192")
    precondition(annotated.filter { !$0.hasPrefix("    ↳") }.joined(separator: "\n") == stack)
    precondition(IOSCrashSourceLines.Table(packed: packed, uuid: "different-image") == nil)
    precondition(IOSCrashSourceLines.Table(packed: packed.dropLast(), uuid: String(uuid)) == nil)
    print("真机报告精确命中 MobileHomePage.kt:192，原始堆栈完整")
}

try verifyReport(tableURL: URL(fileURLWithPath: CommandLine.arguments[1]),
                 reportURL: URL(fileURLWithPath: CommandLine.arguments[2]))
