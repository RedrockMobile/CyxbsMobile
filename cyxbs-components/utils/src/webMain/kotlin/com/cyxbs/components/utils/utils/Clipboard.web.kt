package com.cyxbs.components.utils.utils

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js

/** 在点击事件中申请写入剪贴板，浏览器禁用剪贴板或用户拒绝授权时返回失败。 */
@OptIn(ExperimentalWasmJsInterop::class)
internal actual fun copyPlainText(text: String, onResult: (Boolean) -> Unit) {
  js("""if (navigator.clipboard) {
    navigator.clipboard.writeText(text).then(() => onResult(true), () => onResult(false));
  } else {
    onResult(false);
  }""")
}
