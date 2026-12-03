package crash

import com.google.gson.Gson
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/** 从本变体的 R8 映射中提取 Compose 源文件的行号，输出到变体的 assets。 */
@CacheableTask
abstract class AndroidCrashLinesTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val mappingFile: RegularFileProperty

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val kotlinSources: ConfigurableFileCollection

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val budgetFile: RegularFileProperty

  // 源文件输入已按仓库相对路径跟踪。这里只取模块路径，不把机器上的绝对路径写入产物。
  @get:Internal
  abstract val checkout: DirectoryProperty

  @get:OutputDirectory
  abstract val assets: DirectoryProperty

  /** 只收录原始文件含 @Composable 的栈帧，同文件里的 lambda 也纳入范围。 */
  @TaskAction
  fun generate() {
    val budget = Gson().fromJson(budgetFile.get().asFile.readText(), CrashLinesBudget::class.java)
    val root = checkout.get().asFile
    val composeFiles = mutableMapOf<SourceFile, String>()
    for (file in kotlinSources.files.sortedBy { it.path }) {
      val module = file.relativeTo(root).invariantSeparatorsPath.substringBefore("/src/")
      val source = file.readText()
      if (composableAnnotation.containsMatchIn(source)) {
        val key = SourceFile(packageDeclaration.find(source)?.groupValues?.get(1).orEmpty(), file.name)
        composeFiles.putIfAbsent(key, module)
      }
    }
    val mapping = mappingFile.get().asFile
    val (mapId, originalFiles) = readMappingHeader(mapping)
    val classes = readComposeRanges(mapping, originalFiles, composeFiles)
    val output = assets.file("cyxbs-android-crash-lines.r8lines").get().asFile
    val (table, dropped) = fitTable(mapId, classes, budget)
    output.parentFile.mkdirs()
    output.writeBytes(table)
    logger.lifecycle("Android 崩溃行号表：${table.size} 字节，上限 ${budget.maxBytes} 字节")
    if (dropped.isNotEmpty()) logger.lifecycle("因体积上限跳过模块：${dropped.joinToString()}")
  }
}

private val composableAnnotation = Regex("""@(?:androidx\.compose\.runtime\.)?Composable\b""")
private val packageDeclaration = Regex("""(?m)^[ \t]*package[ \t]+([\w.]+)""")
private val sourceFileRecord = Regex("""# \{"id":"sourceFile","fileName":"([^"]+)"}""")
private val methodRecord = Regex("""\s+(\d+):(\d+):\S+ ([^(\s]+)\([^)]*\)(?::(\d+)(?::(\d+))?)? -> (\S+)""")
private const val MAP_ID_PREFIX = "# pg_map_id: "

/** 两端共用的压缩体积预算和模块优先级。 */
private data class CrashLinesBudget(val maxBytes: Int, val priority: List<String>) {
  /** 子模块继承所属功能模块的优先级。未列出的模块排在最后。 */
  fun priorityOf(module: String): Int =
    priority.indexOfFirst { module.isModuleOf(it) }.takeIf { it >= 0 } ?: priority.size
}

/** 模块与配置路径相同，或在配置模块的子目录下。 */
private fun String.isModuleOf(module: String) = this == module || startsWith("$module/")

/** 用包名区分不同模块里的同名文件，最终只写入弹窗需要的文件名。 */
private data class SourceFile(val packageName: String, val name: String)

/** 剩余行号区间与原始源码位置。linear 表示区间内按偏移递增，否则共用同一原始行。 */
private data class SourceRange(
  val first: Int, val last: Int, val file: String, val line: Int, val linear: Boolean, val module: String,
)

private typealias SourceTable = Map<String, Map<String, Collection<SourceRange>>>

/** 先读原始类和文件名，供第二遍解析内联到其他类里的方法。 */
private fun readMappingHeader(mapping: File): Pair<String, Map<String, String>> {
  val originalFiles = HashMap<String, String>()
  var mapId = ""
  var owner = ""
  mapping.forEachLine { line ->
    when {
      line.startsWith(MAP_ID_PREFIX) -> mapId = line.removePrefix(MAP_ID_PREFIX)
      line.isClassRecord() -> owner = line.substringBefore(" -> ")
      line.startsWith("# {\"id\":\"sourceFile\"") -> {
        sourceFileRecord.matchEntire(line)?.let { originalFiles[owner] = it.groupValues[1] }
      }
    }
  }
  check(mapId.isNotEmpty()) { "R8 映射缺少构建 ID：${mapping.name}" }
  return mapId to originalFiles
}

/** 按 R8 的类头识别原始类与混淆类，成员行单独解析。 */
private fun String.isClassRecord(): Boolean =
  isNotEmpty() && !first().isWhitespace() && first() != '#' && endsWith(':') && contains(" -> ")

/** 映射按从内到外记录同一混淆位置的内联帧，优先保留第一个有 Compose 源码位置的帧。 */
private fun readComposeRanges(
  mapping: File,
  originalFiles: Map<String, String>,
  composeFiles: Map<SourceFile, String>,
): SourceTable {
  val classes = sortedMapOf<String, MutableMap<String, MutableMap<Pair<Int, Int>, SourceRange>>>()
  val filesByOwner = HashMap<String, SourceFile?>()
  var owner = ""
  var obfuscatedClass = ""
  mapping.forEachLine { line ->
    if (line.isClassRecord()) {
      owner = line.substringBefore(" -> ")
      obfuscatedClass = line.substringAfter(" -> ").dropLast(1)
      return@forEachLine
    }
    val match = methodRecord.matchEntire(line) ?: return@forEachLine
    val (_, _, originalMethod, sourceLine, sourceLastLine, obfuscatedMethod) = match.destructured
    val originalOwner = originalMethod.substringBeforeLast('.', owner)
    if (originalOwner !in filesByOwner) {
      filesByOwner[originalOwner] = findComposeFile(originalOwner, originalFiles, composeFiles.keys)
    }
    val file = filesByOwner[originalOwner] ?: return@forEachLine
    val first = match.groupValues[1].toInt()
    val last = match.groupValues[2].toInt()
    val original = sourceLine.toIntOrNull() ?: first
    if (original <= 0 || first > last) return@forEachLine
    val linear = sourceLine.isEmpty() || sourceLastLine.isNotEmpty() && sourceLastLine != sourceLine
    classes.getOrPut(obfuscatedClass) { sortedMapOf() }
      .getOrPut(obfuscatedMethod) { LinkedHashMap() }
      .putIfAbsent(first to last, SourceRange(first, last, file.name, original, linear, composeFiles.getValue(file)))
  }
  return classes.mapValues { (_, methods) -> methods.mapValues { (_, ranges) -> ranges.values } }
}

/** 优先用 R8 的原始文件属性。内联方法的原类已消失时，仅回退到同包中实际存在的 Kotlin 文件。 */
private fun findComposeFile(owner: String, originalFiles: Map<String, String>, composeFiles: Set<SourceFile>): SourceFile? {
  val pkg = owner.substringBeforeLast('.', "")
  val outer = owner.substringBefore('$')
  val fileName = originalFiles[owner] ?: originalFiles[outer]
    ?: (outer.substringAfterLast('.').removeSuffix("Kt") + ".kt")
  return SourceFile(pkg, fileName).takeIf { it in composeFiles }
}

/** 正常情况下保留完整表。超限时按优先级整模块试装，单个模块装不下就继续尝试后面的模块。 */
private fun fitTable(mapId: String, classes: SourceTable, budget: CrashLinesBudget): Pair<ByteArray, List<String>> {
  val full = compressTable(mapId, classes)
  if (full.size <= budget.maxBytes) return full to emptyList()
  val modules = classes.values.asSequence().flatMap { it.values.asSequence() }.flatten()
    .map { it.module }.distinct().sortedWith(compareBy(budget::priorityOf, { it })).toList()
  val kept = mutableSetOf<String>()
  val dropped = mutableListOf<String>()
  var table = compressTable(mapId, emptyMap())
  check(table.size <= budget.maxBytes) { "行号表预算不足以保存表头" }
  for (module in modules) {
    kept.add(module)
    val candidate = compressTable(mapId, classes.selectModules(kept))
    if (candidate.size <= budget.maxBytes) {
      table = candidate
    } else {
      kept.remove(module)
      dropped.add(module)
    }
  }
  return table to dropped
}

/** 裁剪后清掉没有剩余记录的方法和类，缩小文件索引和组头。 */
private fun SourceTable.selectModules(modules: Set<String>): SourceTable = buildMap {
  for ((owner, methods) in this@selectModules) {
    val selected = buildMap {
      for ((method, ranges) in methods) {
        val kept = ranges.filter { it.module in modules }
        if (kept.isNotEmpty()) put(method, kept)
      }
    }
    if (selected.isNotEmpty()) put(owner, selected)
  }
}

/** 返回包内预压缩资源的完整字节，以实际写出的大小判断是否超限。 */
private fun compressTable(mapId: String, classes: SourceTable): ByteArray {
  val buffer = ByteArrayOutputStream()
  DataOutputStream(GZIPOutputStream(buffer).buffered()).use { it.writeTable(mapId, classes) }
  return buffer.toByteArray()
}

/** 写入类和方法索引，再按列写入起始行、区间跨度、文件编号和原始行号。 */
private fun DataOutputStream.writeTable(mapId: String, classes: SourceTable) {
  val ranges = classes.values.flatMap { it.values.flatten() }
  val files = ranges.map { it.file }.toSortedSet()
  val fileIds = files.withIndex().associate { it.value to it.index }
  val columns = Array(4) { IntArray(ranges.size) }
  var row = 0
  writeUTF("CYXBS_R8_LINES_2")
  writeUTF(mapId)
  writeVarInt(files.size)
  files.forEach(::writeUTF)
  writeVarInt(classes.size)
  classes.forEach { (name, methods) ->
    writeUTF(name)
    writeVarInt(methods.size)
    methods.forEach { (method, ranges) ->
      writeUTF(method)
      writeVarInt(ranges.size)
      for (range in ranges.sortedBy { it.first }) {
        columns[0][row] = range.first
        columns[1][row] = range.last - range.first
        columns[2][row] = fileIds.getValue(range.file)
        columns[3][row] = range.line * 2 + if (range.linear) 1 else 0
        row++
      }
    }
  }
  writeVarInt(row)
  val widths = columns.map { values ->
    val bits = Int.SIZE_BITS - (values.maxOrNull() ?: 0).countLeadingZeroBits()
    maxOf(1, (bits + 7) / 8)
  }
  widths.forEach(::writeByte)
  // 每列先写所有记录的低字节，再写更高的字节，方便 GZIP 压缩重复值。
  columns.forEachIndexed { index, values ->
    for (byteIndex in 0 until widths[index]) {
      for (value in values) writeByte(value ushr (byteIndex * 8))
    }
  }
}

/** 用低七位存每段数值，用最高位标记后续字节。 */
private fun DataOutputStream.writeVarInt(value: Int) {
  var remainder = value
  while (remainder > 127) {
    writeByte((remainder and 127) or 128)
    remainder = remainder ushr 7
  }
  writeByte(remainder)
}
