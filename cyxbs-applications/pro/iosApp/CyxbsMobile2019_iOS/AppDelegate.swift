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
        IOSCrashMonitor.installKotlinHandler() // 初始化期间发生的未处理异常也能记录
        // 初始化期间可能清掉上次的个人快照，先注册监听。
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(personalTasksWidgetSnapshotDidChange),
            name: Notification.Name("PersonalTasksWidgetSnapshotDidChange"),
            object: nil
        )
        IOSAppKt.doInitApp(impl: KmpInterfaceImpl()) // Kotlin Multiplatform 工程初始化
        XBSBugly.buglyInit() // 设置bugly
        // Bugly 先安装原生 handler，再由诊断入口记录并转交，避免覆盖已有崩溃上报。
        IOSCrashMonitor.installObjectiveCHandler()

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

    /// 只请求重载自定义事项组件，不改变课表组件的刷新逻辑。
    @objc private func personalTasksWidgetSnapshotDidChange() {
        WidgetCenter.shared.reloadTimelines(ofKind: "CyxbsPersonalTasksWidget")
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

    /// 启动时准备报告路径并安装 Kotlin 异常回调，收到报告后同步写盘。
    static func installKotlinHandler() {
        _ = reportURL
        IOSCrashMonitorKt.installIOSCrashMonitor { report in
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

    // 设置阿里云SDK
    func setupAlicloudSDK() {
        APIConfig.current.apply(APIConfig.current.environment)
        AliyunConfig.ip(byHost: APIConfig.current.environment.host)
    }

    // 设置结束操作
    func setupEnd() {
        UserDefaultsManager.shared.latestOpenApp = Date()
    }
}
