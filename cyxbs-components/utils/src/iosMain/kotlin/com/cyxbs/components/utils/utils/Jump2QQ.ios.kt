package com.cyxbs.components.utils.utils

import platform.Foundation.NSURL
import platform.UIKit.UIApplication

/** 点击后优先打开 QQ，无法打开时才复制。 */
internal actual val platformFeedbackActionLabel: String = "点击跳转QQ反馈群："

/** 使用反馈中心原有的群名片链接，直接依据系统的打开结果判断 QQ 是否可用。 */
internal actual fun tryOpenFeedbackGroup(onUnavailable: () -> Unit) {
  val url = NSURL(string = "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=" +
    Jump2QQHelper.FEED_BACK_QQ_GROUP + "&key=44a6e01f2dab126f87ecd2ec7b7e66ae259b30535fd0c2c25776271e8c0ac08f&card_type=group&source=external")
  UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>()) { opened ->
    if (!opened) onUnavailable()
  }
}
