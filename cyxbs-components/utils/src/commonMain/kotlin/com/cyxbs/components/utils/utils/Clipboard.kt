package com.cyxbs.components.utils.utils

/** 平台剪贴板，供 Compose 界面和原生入口共用。 */
object Clipboard {
  /** 从点击事件写入纯文本，通过 [onResult] 返回结果；浏览器可能异步拒绝写入。 */
  fun copy(text: String, onResult: (Boolean) -> Unit = {}) = copyPlainText(text, onResult)
}

/** 平台负责写入并在操作结束后回调。 */
internal expect fun copyPlainText(text: String, onResult: (Boolean) -> Unit)
