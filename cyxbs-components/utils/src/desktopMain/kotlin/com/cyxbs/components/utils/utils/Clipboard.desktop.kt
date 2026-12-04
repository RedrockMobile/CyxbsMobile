package com.cyxbs.components.utils.utils

import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** 将纯文本写入桌面系统剪贴板；剪贴板忙或不可用时返回失败。 */
internal actual fun copyPlainText(text: String, onResult: (Boolean) -> Unit) {
  onResult(runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
  }.isSuccess)
}
