package com.cyxbs.components.base.crash

import com.cyxbs.components.config.service.implOrNull
import com.cyxbs.components.utils.utils.get.getAppVersionCode
import com.cyxbs.components.utils.utils.get.getAppVersionName

internal const val dialogOriginSeparator = "\n\nDialog 触发来源：\n"
private const val versionPrefix = "版本："

/** 可选的堆栈格式化服务，供弹窗预览调用。 */
fun interface CrashStackFormatter {
  /** 格式化 [stack] 用于显示。[fromSavedReport] 表示堆栈来自上次运行时保存的报告。 */
  fun format(stack: String, fromSavedReport: Boolean): String
}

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

/** 从报告提取标题、版本和预览堆栈。触发来源最多显示五帧，复制使用原报告。 */
internal fun crashReportPreview(
  report: String,
  formatter: CrashStackFormatter? = CrashStackFormatter::class.implOrNull(),
): CrashReportPreview {
  val header = if (report.startsWith("类型：")) report.substringBefore("\n\n", "") else ""
  val recordedVersionLine = header.lineSequence().firstOrNull { it.startsWith(versionPrefix) }
  val fromSavedReport = header.isNotEmpty()
  val body = if (fromSavedReport) report.substringAfter("\n\n").ifBlank { report } else report
  val split = body.lastIndexOf(dialogOriginSeparator)
  val exception = if (split < 0) body else body.substring(0, split)
  val stack = buildString {
    append(formatter?.format(exception, fromSavedReport) ?: exception)
    if (split >= 0) {
      append(dialogOriginSeparator)
      // 按原始帧裁剪，避免新增的源码位置占用五帧限额。
      val origin = body.substring(split + dialogOriginSeparator.length).lineSequence().take(5).joinToString("\n")
      append(formatter?.format(origin, fromSavedReport) ?: origin)
    }
  }
  return CrashReportPreview(exception.lineSequence().first(), stack, recordedVersionLine)
}
