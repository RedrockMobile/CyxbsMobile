package com.cyxbs.components.utils.utils

/** 点击后直接复制反馈群号。 */
internal actual val platformFeedbackActionLabel: String = "点击复制QQ反馈群："

/** 桌面端和浏览器直接走公共的复制群号流程。 */
internal actual fun tryOpenFeedbackGroup(onUnavailable: () -> Unit) = onUnavailable()
