package com.cyxbs.components.config

import kotlin.concurrent.Volatile

/**
 * .
 *
 * @author 985892345
 * @date 2025/1/4
 */

// 应用名称
expect val appName: String

@Volatile
private var debugMode = false

/** 由各端入口在安装异常处理器和初始化服务前写入当前进程的调试模式。 */
fun initDebugMode(debug: Boolean) {
  debugMode = debug
}

/** 返回宿主指定的调试模式。入口尚未执行时默认关闭调试功能。 */
fun isDebug(): Boolean = debugMode

expect val appPlatform: Platform

enum class Platform {
  Android,
  IOS,
  Web,
  Desktop,
}
