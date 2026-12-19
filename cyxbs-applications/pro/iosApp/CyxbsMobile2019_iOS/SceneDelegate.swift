//
//  SceneDelegate.swift
//  CyxbsMobile2019_iOS
//
//  Created by Codex on 2026/9/20.
//  Copyright © 2026 Redrock. All rights reserved.
//

import UIKit
import CyxbsApplicationsMultiplatform

/// 将 UIKit 的 Scene 回调交给 Kotlin，原生导航控制器和崩溃文件仍由 Swift 提供。
class SceneDelegate: UIResponder, UIWindowSceneDelegate {

    private let composeScene = IOSScene()

    // MARK: - UIWindowSceneDelegate

    /// 保留 UIWindowSceneDelegate 的窗口属性，由 Kotlin 管理实际窗口。
    var window: UIWindow? {
        get { composeScene.window }
        set { composeScene.window = newValue }
    }

    /// UIKit 在 Scene 连接时调用；Kotlin 依次创建窗口、处理冷启动链接和上次崩溃报告。
    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        composeScene.connect(
            scene: scene,
            options: connectionOptions,
            wrapRootController: { CustomNavigationController(rootViewController: $0) },
            showPendingCrashReport: IOSCrashMonitor.showPendingReport
        )
    }

    /// 系统把过时的实时活动标记为 stale，但不会保证后台准时移除。
    func sceneDidBecomeActive(_ scene: UIScene) {
        guard #available(iOS 16.2, *) else { return }
        Task { @MainActor in
            await CourseLiveActivityController.shared.removeExpired()
        }
    }

    /// UIKit 向已连接的 Scene 递送 URL 时调用，和冷启动共用同一条 CMP 导航入口。
    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        composeScene.openExternalAppUrls(contexts: URLContexts)
    }
}
