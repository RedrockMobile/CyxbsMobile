package com.cyxbs.components.utils.utils

import com.cyxbs.components.utils.extensions.toast

/** 掌邮反馈群入口，供共享页面和原生页面从点击事件直接调用。 */
object Jump2QQHelper {
  const val FEED_BACK_QQ_GROUP = "570919844"

  /** 反馈入口的界面文案，由平台按默认的点击行为提供。 */
  val feedbackActionLabel: String get() = platformFeedbackActionLabel

  /** 尝试打开 QQ；平台不支持或系统拒绝打开时复制群号，复制完成后提示用户。 */
  fun onFeedBackClick() {
    tryOpenFeedbackGroup {
      Clipboard.copy(FEED_BACK_QQ_GROUP) { copied ->
        toast(if (copied) "已复制反馈群号 $FEED_BACK_QQ_GROUP" else "请手动复制反馈群号 $FEED_BACK_QQ_GROUP")
      }
    }
  }
}

/** 说明点击反馈入口时优先打开 QQ 或直接复制群号。 */
internal expect val platformFeedbackActionLabel: String

/** 由平台调用 QQ，无法打开时在界面线程回调 [onUnavailable]。 */
internal expect fun tryOpenFeedbackGroup(onUnavailable: () -> Unit)
