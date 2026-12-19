import UIKit
import CyxbsApplicationsMultiplatform

/// 把 UIKit 的窗口和 URL 回调转到共用的 Kotlin 场景。
final class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    private let composeScene = IOSScene()

    // MARK: - UIWindowSceneDelegate

    /// 由 Kotlin 持有窗口，Swift 属性遵循 UIKit 协议。
    var window: UIWindow? {
        get { composeScene.window }
        set { composeScene.window = newValue }
    }

    /// UIKit 连接 Scene 时由 Kotlin 创建窗口、安装 Compose 异常拦截并展示上次的报告。
    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        composeScene.connect(
            scene: scene,
            options: connectionOptions,
            wrapRootController: { $0 },
            showPendingCrashReport: IOSCrashMonitor.showPendingReport
        )
    }

    /// 将 UIKit 递送给已连接窗口的 URL 转交同一个导航入口。
    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        composeScene.openExternalAppUrls(contexts: URLContexts)
    }
}
