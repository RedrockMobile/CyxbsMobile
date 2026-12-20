package com.cyxbs.components.utils.utils

import platform.UIKit.UIPasteboard

/** UIKit 同步写入通用剪贴板。 */
internal actual fun copyPlainText(text: String, onResult: (Boolean) -> Unit) {
  UIPasteboard.generalPasteboard.string = text
  onResult(true)
}
