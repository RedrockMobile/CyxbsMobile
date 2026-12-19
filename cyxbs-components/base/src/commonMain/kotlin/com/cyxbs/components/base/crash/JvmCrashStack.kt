package com.cyxbs.components.base.crash

private val jvmFrame = Regex("""\s*at\s+([^\s()]+)\.([^.\s()]+)\(([^()]*)\)""")

/** 简写 JVM 栈帧的类和方法名。[formatLocation] 返回空时，按 JVM 原有位置格式展示。 */
internal fun formatJvmCrashStack(
  stack: String,
  formatLocation: (owner: String, method: String, location: String) -> String? = { _, _, _ -> null },
): String = stack.lineSequence().joinToString("\n") { line ->
  val frame = jvmFrame.matchEntire(line) ?: return@joinToString line
  val (_, owner, method, location) = frame.groupValues
  val call = "...${owner.substringAfterLast('/').substringAfterLast('.')}.$method"
  call + (formatLocation(owner, method, location) ?: formatJvmLocation(location))
}

/** 有文件和有效行号时将来源移到下一行，占位符则缩成省略号。 */
private fun formatJvmLocation(location: String): String {
  val file = location.substringBeforeLast(':')
  val line = location.substringAfterLast(':', "").toIntOrNull()
  return when {
    file == "SourceFile" || file == "Unknown Source" -> "(...)"
    file.isNotBlank() && line != null && line > 0 -> "\n  ↳ $location"
    else -> "($location)"
  }
}
