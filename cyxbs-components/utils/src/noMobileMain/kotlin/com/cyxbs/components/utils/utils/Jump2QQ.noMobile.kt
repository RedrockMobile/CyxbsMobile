package com.cyxbs.components.utils.utils

/** 桌面端和浏览器直接走公共的复制群号流程。 */
internal actual fun tryOpenFeedbackGroup(onUnavailable: () -> Unit) = onUnavailable()
