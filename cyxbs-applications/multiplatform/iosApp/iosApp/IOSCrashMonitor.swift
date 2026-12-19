import Foundation
import CyxbsApplicationsMultiplatform

/// 保存独立 iOS 壳的未处理异常，并在下次启动时交给共用崩溃弹窗。
enum IOSCrashMonitor {
    private static let reportURL = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("cyxbs-last-crash.txt")
    private static var previousObjectiveCHandler: NSUncaughtExceptionHandler?

    /// 在主线程启动时安装一次，提前准备路径以便在异常线程上同步保存。
    static func install() {
        _ = reportURL
        IOSCrashMonitorKt.installIOSCrashMonitor(reportException: nil) { report in
            writeReport(report)
        }
        previousObjectiveCHandler = NSGetUncaughtExceptionHandler()
        NSSetUncaughtExceptionHandler { exception in
            let stack = "\(exception.name.rawValue): \(exception.reason ?? "")\n"
                + exception.callStackSymbols.joined(separator: "\n")
            // C 异常回调只能引用静态成员，避免隐式捕获当前上下文。
            let report = IOSCrashMonitorKt.formatIOSCrashReport(
                kind: "Objective-C NSException", stack: stack
            )
            IOSCrashMonitor.writeReport(report)
            IOSCrashMonitor.previousObjectiveCHandler?(exception)
        }
    }

    /// 只在共用导航队列接收报告后删除文件，入队失败可在下次启动重试。
    static func showPendingReport() {
        guard let report = try? String(contentsOf: reportURL, encoding: .utf8),
              IOSCrashMonitorKt.showIOSCrashReport(report: report) else { return }
        try? FileManager.default.removeItem(at: reportURL)
    }

    /// 在异常所在的线程写入 Kotlin 生成的报告，供下次启动读取。
    private static func writeReport(_ report: String) {
        do {
            try report.write(to: reportURL, atomically: true, encoding: .utf8)
        } catch {
            NSLog("保存异常报告失败：%@", String(describing: error))
        }
    }
}
