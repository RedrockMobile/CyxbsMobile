package com.cyxbs.components.base.crash

import com.cyxbs.components.config.Platform
import com.cyxbs.components.utils.utils.get.getAppVersionCode
import com.cyxbs.components.utils.utils.get.getAppVersionName

internal const val dialogOriginSeparator = "\n\nDialog 触发来源：\n"
private val jvmFrame = Regex("""\s*at\s+([^\s()]+)\.([^.\s()]+)\(([^()]*)\)""")
private const val R8_MAP_PREFIX = "r8-map-id-"
private const val versionPrefix = "版本："

/** 按报告自带的 R8 构建 ID 和混淆帧查找当前安装包的原始源码位置。 */
internal expect fun resolveAndroidCrashLine(mapId: String, owner: String, method: String, line: Int): String?

/** 弹窗用的标题、堆栈和版本。上次崩溃的版本来自报告头，避免误用重启后的应用版本。 */
internal class CrashReportPreview(
  val title: String,
  val stack: String,
  private val recordedVersionLine: String?,
) {
  val versionLine: String = recordedVersionLine ?: "$versionPrefix${getAppVersionName()} (${getAppVersionCode()})"

  /** 把版本补在复制文本开头。原报告已有版本时直接返回原文，保留全部堆栈。 */
  fun reportForCopy(report: String): String =
    if (recordedVersionLine == null) "$versionLine\n\n$report" else report
}

/** 生成弹窗文本，提取 iOS 异常消息并整理 JVM 源码位置；仅弹窗触发路径限五帧。 */
internal fun crashReportPreview(
  report: String,
  platform: Platform,
  resolveLocation: (String, String, String, Int) -> String? = ::resolveAndroidCrashLine,
): CrashReportPreview {
  val header = if (platform == Platform.IOS && report.startsWith("类型：")) report.substringBefore("\n\n", "") else ""
  val recordedVersionLine = header.lineSequence().firstOrNull { it.startsWith(versionPrefix) }
  val body = if (header.isEmpty()) report else report.substringAfter("\n\n").ifBlank { report }
  val split = body.lastIndexOf(dialogOriginSeparator)
  val exception = if (split < 0) body else body.substring(0, split)
  val formatFrame: (String) -> String = { line ->
    compactJvmFrame(line, resolveLocation, sourceOnNextLine = platform == Platform.Desktop)
  }
  val stack = buildString {
    if (platform == Platform.Android || platform == Platform.Desktop) {
      exception.lineSequence().joinTo(this, separator = "\n", transform = formatFrame)
    } else append(exception)
    if (split >= 0) {
      append(dialogOriginSeparator)
      body.substring(split + dialogOriginSeparator.length).lineSequence()
        .take(5) // 崩溃 dialog 触发来源只保留 5 条
        .joinTo(this, separator = "\n", transform = formatFrame)
    }
  }
  return CrashReportPreview(exception.lineSequence().first(), stack, recordedVersionLine)
}

/** 简写 JVM 帧的类和方法名。R8 还原的位置换行显示，Desktop 的原始位置也通过 [sourceOnNextLine] 换行。 */
private fun compactJvmFrame(
  line: String,
  resolveLocation: (String, String, String, Int) -> String?,
  sourceOnNextLine: Boolean,
): String {
  val frame = jvmFrame.matchEntire(line) ?: return line
  val (_, owner, method, location) = frame.groupValues
  val file = location.substringBeforeLast(':')
  val call = "...${owner.substringAfterLast('/').substringAfterLast('.')}.$method"
  val hasR8Map = file.startsWith(R8_MAP_PREFIX)
  val position = when {
    hasR8Map || file.startsWith("R8\$\$") || file.startsWith("D8\$\$") -> "..."
    file == "SourceFile" || file == "Unknown Source" -> "..."
    else -> location
  }
  val compact = "$call($position)"
  val number = location.substringAfterLast(':', "").toIntOrNull() ?: return compact
  if (hasR8Map) {
    val original = resolveLocation(file.removePrefix(R8_MAP_PREFIX), owner, method, number) ?: return compact
    return "$compact\n  ↳ $original"
  }
  return if (sourceOnNextLine && position != "..." && file.isNotBlank() && number > 0) "$call\n  ↳ $location" else compact
}
