package com.cyxbs.components.base.crash

import com.g985892345.provider.api.annotation.ImplProvider

/** 简写桌面端堆栈，直接使用栈帧自带的文件和行号。 */
@ImplProvider(clazz = CrashStackFormatter::class)
internal object DesktopCrashStackFormatter : CrashStackFormatter {
  override fun format(stack: String, fromSavedReport: Boolean): String = formatJvmCrashStack(stack)
}
