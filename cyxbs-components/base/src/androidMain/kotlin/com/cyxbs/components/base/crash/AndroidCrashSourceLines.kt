package com.cyxbs.components.base.crash

import com.cyxbs.components.init.appContext
import com.g985892345.provider.api.annotation.ImplProvider
import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

private const val R8_MAP_PREFIX = "r8-map-id-"

// 调试包没有映射。首次展示混淆堆栈时才读取，读取失败仍能显示报告本身。
private val androidCrashLines by lazy {
  runCatching {
    appContext.assets.open("cyxbs-android-crash-lines.r8lines").use { AndroidCrashLines.read(it) }
  }.getOrNull()
}

/** 使用 Android 包内的 R8 映射补齐源码位置，构建 ID 不匹配时保留简写帧。 */
@ImplProvider(clazz = CrashStackFormatter::class)
internal object AndroidCrashStackFormatter : CrashStackFormatter {
  /** 仅处理堆栈预览；遇到混淆帧时再读取映射资源。 */
  override fun format(stack: String, fromSavedReport: Boolean): String = formatAndroidCrashStack(stack)
}

/** 隐藏 R8/D8 的位置占位符，使用 [resolveLocation] 找到源码时在下一行显示文件和行号。 */
internal fun formatAndroidCrashStack(
  stack: String,
  resolveLocation: (mapId: String, owner: String, method: String, line: Int) -> String? = { mapId, owner, method, line ->
    androidCrashLines?.resolve(mapId, owner, method, line)
  },
): String = formatJvmCrashStack(stack) { owner, method, location ->
  val file = location.substringBeforeLast(':')
  when {
    file.startsWith(R8_MAP_PREFIX) -> {
      val line = location.substringAfterLast(':', "").toIntOrNull()
      val source = line?.let { resolveLocation(file.removePrefix(R8_MAP_PREFIX), owner, method, it) }
      if (source == null) "(...)" else "(...)\n  ↳ $source"
    }
    file.startsWith("R8$$") || file.startsWith("D8$$") -> "(...)"
    else -> null
  }
}

/** 保存解压后的列数据和方法索引，查行号时只读取对应方法的区间。 */
internal class AndroidCrashLines private constructor(
  private val mapId: String,
  private val files: List<String>,
  private val classes: Map<String, Map<String, IntRange>>,
  private val bytes: ByteArray,
  private val rowCount: Int,
  private val columns: IntArray,
  private val widths: IntArray,
) {
  /** 按混淆类、方法和行号查找唯一源码位置，超出区间或构建不匹配时返回空。 */
  fun resolve(mapId: String, owner: String, method: String, line: Int): String? {
    if (mapId != this.mapId) return null
    val rows = classes[owner]?.get(method) ?: return null
    var result: String? = null
    for (row in rows) {
      val first = value(0, row)
      if (first > line) break
      if (line - first > value(1, row)) continue
      val encodedLine = value(3, row)
      val sourceLine = (encodedLine ushr 1) + if (encodedLine and 1 != 0) line - first else 0
      val file = files.getOrNull(value(2, row)) ?: return null
      val location = "$file:$sourceLine"
      // 栈帧没有参数签名，重载区间给出不同位置时无法确定唯一结果。
      if (result != null && result != location) return null
      result = location
    }
    return result
  }

  /** 同一列的相邻字节平面相隔一整列的行数，按小端顺序取出指定记录。 */
  private fun value(column: Int, row: Int): Int {
    var result = 0
    for (byteIndex in 0 until widths[column]) {
      val offset = columns[column] + byteIndex * rowCount + row
      result = result or ((bytes[offset].toInt() and 255) shl (8 * byteIndex))
    }
    return result
  }

  companion object {
    /** 解压并读取名称索引。列数据留在同一块缓冲区，避免为每行创建对象。 */
    fun read(asset: InputStream): AndroidCrashLines {
      val bytes = GZIPInputStream(asset).use { it.readBytes() }
      return DataInputStream(bytes.inputStream()).use { input ->
        check(input.readUTF() == "CYXBS_R8_LINES_2")
        val mapId = input.readUTF()
        val files = List(input.readVarInt()) { input.readUTF() }
        var nextRow = 0
        val classes = buildMap {
          repeat(input.readVarInt()) {
            val owner = input.readUTF()
            val methods = buildMap {
              repeat(input.readVarInt()) {
                val method = input.readUTF()
                val rows = input.readVarInt()
                put(method, nextRow until nextRow + rows)
                nextRow += rows
              }
            }
            put(owner, methods)
          }
        }
        val rowCount = input.readVarInt()
        val widths = IntArray(4) { input.readUnsignedByte() }
        check(rowCount == nextRow && widths.all { it in 1..4 })
        check(rowCount.toLong() * widths.sum() == input.available().toLong())
        var offset = bytes.size - input.available()
        val columns = IntArray(4) { index -> offset.also { offset += widths[index] * rowCount } }
        AndroidCrashLines(mapId, files, classes, bytes, rowCount, columns, widths)
      }
    }
  }
}

/** 读取以最高位标记后续字节的非负整数。 */
private fun DataInputStream.readVarInt(): Int {
  var value = 0
  for (shift in 0..28 step 7) {
    val byte = readUnsignedByte()
    value = value or ((byte and 127) shl shift)
    if (byte < 128) return value
  }
  error("崩溃行号表包含无效数值")
}
