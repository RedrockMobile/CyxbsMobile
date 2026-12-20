import UIKit
import CyxbsApplicationsMultiplatform

/// 初始化独立 iOS 壳的 Kotlin 运行时和全局崩溃记录。
@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    /// 在 Kotlin 初始化前安装异常回调，记录初始化期间的未处理异常。
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
    ) -> Bool {
        IOSCrashMonitor.install()
        IOSAppKt.doInitApp(impl: KmpInterfaceImpl())
        return true
    }
}
