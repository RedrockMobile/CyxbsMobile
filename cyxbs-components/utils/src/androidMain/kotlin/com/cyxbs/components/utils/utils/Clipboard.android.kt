package com.cyxbs.components.utils.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.cyxbs.components.init.appContext

/** 使用应用上下文写入纯文本，无需持有当前的 Activity。 */
internal actual fun copyPlainText(text: String, onResult: (Boolean) -> Unit) {
  val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  onResult(runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("掌邮", text)) }.isSuccess)
}
