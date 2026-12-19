package com.cyxbs.components.base.crash

import com.cyxbs.components.init.reportIOSException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import platform.UIKit.UIWindow

/**
 * 在主线程为新建的 [window] 安装 Compose Effect 监督层，未处理的 Effect 异常交给共用弹窗。
 * 需在设置根控制器前调用一次，避免替换已有视图正在使用的重组器。
 */
fun installIOSComposeEffectHook(window: UIWindow) {
  val handler = CoroutineExceptionHandler { _, throwable ->
    // Effect 异常被监督层接住，不会终止进程。先上报，再保留原来的弹窗。
    reportIOSException("Compose Effect", throwable)
    CrashDialog.show(throwable)
  }
  val context = ComposeEffectCoroutineContext(Dispatchers.Main, handler)
  // Compose 1.13.0 尚未公开 iOS 窗口级的 Effect 上下文入口，升级 Compose 或 Kotlin 时须复验此处。
  @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
  androidx.compose.ui.platform.FrameChoreographer.configureForWindow(window, context)
}
