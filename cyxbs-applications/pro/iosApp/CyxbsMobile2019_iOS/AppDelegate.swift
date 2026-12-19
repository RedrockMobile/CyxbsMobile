//
//  AppDelegate.swift
//  CyxbsMobile2019_iOS
//
//  Created by SSR on 2023/9/1.
//  Copyright © 2023 Redrock. All rights reserved.
//

import UIKit
import XBSBugly
import CyxbsApplicationsMultiplatform
import WidgetKit

@main
class AppDelegate: UIResponder, UIApplicationDelegate {

    // 应用程序启动时调用的方法
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {

        // 版本迁移会清空整个 UserDefaults，必须在写入网络环境前完成。
        // 提前初始化也避免首次登录才触发清理，导致旧原生模块丢失 baseURL。
        _ = CacheManager.shared
        // 网络环境必须先于 CMP 初始化，避免恢复登录态时旧原生模块读取不到 baseURL。
        setupAlicloudSDK() // 设置网络环境和阿里云SDK
        // 在 KMP 初始化前准备好上报入口，同时让本地 NSException 处理器保留 Bugly 的调用链。
        XBSBugly.buglyInit()
        IOSCrashMonitor.installKotlinHandler()
        IOSCrashMonitor.installObjectiveCHandler()
        IOSAppKt.doInitApp(impl: KmpInterfaceImpl())

        // KMP 发布快照后由应用进程请求 WidgetKit 重载；扩展本身只读取 App Group 文件。
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(courseWidgetSnapshotDidChange),
            name: Notification.Name("CourseWidgetSnapshotDidChange"),
            object: nil
        )

        return true
    }

    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(
            name: "Default Configuration",
            sessionRole: connectingSceneSession.role
        )
        configuration.delegateClass = SceneDelegate.self
        return configuration
    }

    // 当应用程序进入后台时调用的方法
    func applicationDidEnterBackground(_ application: UIApplication) {
        setupEnd() // 设置结束操作
    }

    // 当应用程序终止时调用的方法
    func applicationWillTerminate(_ application: UIApplication) {
        setupEnd() // 设置结束操作
    }

    /// 收到课表最终快照提交事件后请求刷新所有本应用的小组件；实际刷新时机由系统决定。
    @objc private func courseWidgetSnapshotDidChange() {
        WidgetCenter.shared.reloadAllTimelines()
    }
}

/// 最小化 iOS 异常诊断：同步保存未处理异常，下次启动展示原始 release 堆栈。
/// 不覆盖 Swift fatalError、内存访问错误等信号，也不在异常状态中尝试运行 UIKit 或恢复 RunLoop。
enum IOSCrashMonitor {
    private static var previousObjectiveCHandler = NSGetUncaughtExceptionHandler()
    private static var installed = false
    private static let reportURL = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("cyxbs-last-crash.txt")

    /// 所有 Kotlin 异常都在原线程交给 Bugly，只有致命异常需要留给下次启动展示。
    static func installKotlinHandler() {
        _ = reportURL
        IOSCrashMonitorKt.installIOSCrashMonitor(reportException: XBSBugly.reportKotlinException) { report in
            writeReport(report)
        }
    }

    /// 在 Bugly 初始化后安装一次；保留已有 NSException handler 的调用链。
    static func installObjectiveCHandler() {
        guard !installed else { return }
        installed = true
        previousObjectiveCHandler = NSGetUncaughtExceptionHandler()
        NSSetUncaughtExceptionHandler { exception in
            let report = IOSCrashMonitorKt.formatIOSCrashReport(
                kind: "Objective-C NSException",
                stack: "\(exception.name.rawValue): \(exception.reason ?? "")\n"
                    + exception.callStackSymbols.joined(separator: "\n")
            )
            IOSCrashMonitor.writeReport(report)
            IOSCrashMonitor.previousObjectiveCHandler?(exception)
        }
    }

    /// 异常线程中只同步写入文件和 stderr；文件记录不依赖崩溃后的事件循环继续执行。
    private static func writeReport(_ report: String) {
        do {
            try report.write(to: reportURL, atomically: true, encoding: .utf8)
        } catch {
            NSLog("保存异常报告失败：%@", String(describing: error))
        }
        FileHandle.standardError.write(Data((report + "\n").utf8))
    }

    /// 导航队列接收上次报告后立即删除本地文件；入队失败则留到下次启动重试。
    static func showPendingReport() {
        guard let report = try? String(contentsOf: reportURL, encoding: .utf8) else { return }
        guard IOSCrashMonitorKt.showIOSCrashReport(report: report) else { return }
        try? FileManager.default.removeItem(at: reportURL)
    }
}

// MARK: - 设置

extension AppDelegate {

    /// 初始化原生接口地址并预取当前域名的解析结果。
    func setupAlicloudSDK() {
        APIConfig.current.syncBaseURLToObjectiveC()
        AliyunConfig.ip(byHost: APIConfig.current.environment.host)
    }

    // 设置结束操作
    func setupEnd() {
        UserDefaultsManager.shared.latestOpenApp = Date()
    }
}
