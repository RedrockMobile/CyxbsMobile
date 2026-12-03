package com.cyxbs.components.base.crash

import com.cyxbs.components.config.Platform

internal const val dialogOriginSeparator = "\n\nDialog 触发来源：\n"
private val jvmFrame = Regex("""\s*at\s+([^\s()]+)\.([^.\s()]+)\(([^()]*)\)""")
private const val R8_MAP_PREFIX = "r8-map-id-"

/** 按报告自带的 R8 构建 ID 和混淆帧查找当前安装包的原始源码位置。 */
internal expect fun resolveAndroidCrashLine(mapId: String, owner: String, method: String, line: Int): String?

/** 弹窗用的标题和堆栈。复制和上报仍使用调用方持有的报告原文。 */
internal class CrashReportPreview(val title: String, val stack: String)

/** 取出 iOS 报告头之后的异常消息；仅弹窗触发路径限五帧，异常本身及其 cause 全部保留。 */
internal fun crashReportPreview(
  report: String,
  platform: Platform,
  resolveLocation: (String, String, String, Int) -> String? = ::resolveAndroidCrashLine,
): CrashReportPreview {
  val body = if (platform == Platform.IOS && report.startsWith("类型：")) {
    report.substringAfter("\n\n", report).ifBlank { report }
  } else report
  val split = body.lastIndexOf(dialogOriginSeparator)
  val exception = if (split < 0) body else body.substring(0, split)
  val stack = buildString {
    if (platform == Platform.Android) {
      exception.lineSequence().joinTo(this, separator = "\n") { compactJvmFrame(it, resolveLocation) }
    } else append(exception)
    if (split >= 0) {
      append(dialogOriginSeparator)
      body.substring(split + dialogOriginSeparator.length).lineSequence()
        .take(5) // 崩溃 dialog 触发来源只保留 5 条
        .joinTo(this, separator = "\n") { compactJvmFrame(it, resolveLocation) }
    }
  }
  return CrashReportPreview(exception.lineSequence().first(), stack)
}

/** 简写 JVM 帧；命中 R8 映射时把源码位置放在下一行，避免类名过长把行号挤出首屏。 */
private fun compactJvmFrame(line: String, resolveLocation: (String, String, String, Int) -> String?): String {
  val frame = jvmFrame.matchEntire(line) ?: return line
  val (_, owner, method, location) = frame.groupValues
  val file = location.substringBefore(':')
  val position = when {
    file.startsWith(R8_MAP_PREFIX) || file.startsWith("R8\$\$") || file.startsWith("D8\$\$") -> "..."
    file == "SourceFile" || file == "Unknown Source" -> "..."
    else -> location
  }
  val compact = "...${owner.substringAfterLast('.')}.$method($position)"
  if (!file.startsWith(R8_MAP_PREFIX)) return compact
  val number = location.substringAfter(':', "").toIntOrNull() ?: return compact
  val original = resolveLocation(file.removePrefix(R8_MAP_PREFIX), owner, method, number) ?: return compact
  return "$compact\n  ↳ $original"
}
