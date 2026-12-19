package com.cyxbs.components.init

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.concurrent.Volatile

/** 正式宿主启动时注册，异常可能来自任意线程。独立测试壳不需要依赖 Bugly。 */
@Volatile
var iosExceptionReporter: ((source: String, error: Throwable) -> Unit)? = null

/** 同步转交原始异常，避免上报失败打断 Compose 弹窗或替换原始崩溃。 */
fun reportIOSException(source: String, error: Throwable) {
  runCatching { iosExceptionReporter?.invoke(source, error) }
    .onFailure { println("iOS 异常上报失败：${it::class.simpleName}") }
}

// SupervisorJob 隔离子任务失败，未处理异常到这里就结束了，不会再进入 Native 崩溃回调。
private val AppCoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
  reportIOSException("appCoroutineScope", throwable)
}

/**
 * 应用级别的协程作用域
 * - 该作用域必须是 SupervisorJob，防止协程异常的传播
 */
actual val appCoroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + AppCoroutineExceptionHandler)
