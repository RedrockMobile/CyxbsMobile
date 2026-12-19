package com.cyxbs.components.base.crash

import com.g985892345.provider.api.annotation.ImplProvider
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfURL
import platform.darwin.LC_UUID
import platform.posix.Dl_info
import platform.posix.dladdr
import platform.zlib.Z_OK
import platform.zlib.uncompress
import kotlin.uuid.Uuid

/** 读取与当前 Kotlin 镜像匹配的内置行号表，供弹窗和崩溃报告共用。 */
@OptIn(ExperimentalForeignApi::class)
@ImplProvider(clazz = CrashStackFormatter::class)
object IOSCrashSourceLines : CrashStackFormatter {
  private val image = findImage()
  private val table = readTable(image.uuid)
  private val frame = Regex("""^\s*(?:at\s+)?\d+\s+.+?\s+0x([0-9a-fA-F]+)\s+.*$""")

  val imageUUID: String get() = image.uuid
  val loadAddress: ULong get() = image.address

  /** 在启动阶段触发对象初始化，提前加载行号表。 */
  fun prepare() = Unit

  /** 保存的报告已经按崩溃时的镜像解析过，重启后直接展示当时的结果。 */
  override fun format(stack: String, fromSavedReport: Boolean): String =
    if (fromSavedReport) stack else annotate(stack)

  /** 查找本次运行的堆栈地址，补上查到的文件名和行号。 */
  fun annotate(stack: String): String {
    val sourceLines = table ?: return stack
    return stack.lineSequence().joinToString("\n") { line ->
      val address = frame.find(line)?.groupValues?.get(1)?.toULongOrNull(16)
      val location = address?.takeIf { it >= loadAddress }
        ?.let { sourceLines.find((it - loadAddress) / sourceLines.unit) }
      if (location == null) line else "$line\n    ↳ $location"
    }
  }

  /** 记录当前镜像的 UUID 和加载地址，供地址转换与离线诊断使用。 */
  private data class Image(val uuid: String, val address: ULong)

  /** 通过本模块函数定位镜像，同时适配 Release 主程序和 Xcode Debug Dylib。 */
  private fun findImage(): Image = memScoped {
    val info = alloc<Dl_info>()
    if (dladdr(staticCFunction(::crashImageAnchor), info.ptr) == 0) return@memScoped Image("unknown", 0uL)
    val base = info.dli_fbase ?: return@memScoped Image("unknown", 0uL)
    val address = base.rawValue.toLong().toULong()
    val words = base.reinterpret<UIntVar>()
    // mach_header_64 占八个字，后续每条 load command 的第二个字记录其字节数。
    if (words[0] != 0xfeedfacfu) return@memScoped Image("unknown", address)
    val end = 8 + (words[5] / 4u).toInt()
    var offset = 8
    repeat(words[4].toInt()) {
      if (offset > end - 2) return@memScoped Image("unknown", address)
      val size = (words[offset + 1] / 4u).toInt()
      if (size < 2 || size > end - offset) return@memScoped Image("unknown", address)
      if (words[offset] == LC_UUID.toUInt() && size >= 6) {
        val bytes = (words + (offset + 2))!!.reinterpret<ByteVar>().readBytes(16)
        return@memScoped Image(Uuid.fromByteArray(bytes).toString().uppercase(), address)
      }
      offset += size
    }
    Image("unknown", address)
  }

  /** 解压内置资源，校验镜像 UUID 和分列布局后才允许查询。 */
  private fun readTable(uuid: String): Table? {
    val url = NSBundle.mainBundle.URLForResource("cyxbs-crash-lines", withExtension = "bin") ?: return null
    val resource = NSData.dataWithContentsOfURL(url) ?: return null
    val packed = resource.bytes?.reinterpret<ByteVar>()?.readBytes(resource.length.toInt()) ?: return null
    if (packed.size <= 4) return null
    val length = packed.word(0)
    if (length <= 0) return null
    val bytes = ByteArray(length)
    val valid = memScoped {
      val actualLength = alloc<ULongVar>().apply { value = length.toULong() }
      val status = bytes.usePinned { destination ->
        packed.usePinned { source ->
          uncompress(
            destination.addressOf(0).reinterpret(),
            actualLength.ptr,
            source.addressOf(4).reinterpret(),
            (packed.size - 4).toULong(),
          )
        }
      }
      status == Z_OK && actualLength.value == length.toULong()
    }
    if (!valid) return null
    val newline = bytes.indexOf(10.toByte())
    if (newline < 0) return null
    val header = runCatching { Json.decodeFromString<Header>(bytes.decodeToString(endIndex = newline)) }.getOrNull()
      ?: return null
    if (header.version != 2 || header.uuid != uuid || header.unit !in listOf(1, 4)) return null
    if (header.columnWidths.size != 4 || header.columnWidths.any { it !in 1..4 }) return null
    val blockStart = newline + 1
    if (header.blockCount !in 0..(length - blockStart) / 8 ||
      header.rowCount !in header.blockCount..(length - blockStart) ||
      (header.blockCount == 0) != (header.rowCount == 0)) return null
    var nextColumn = blockStart + header.blockCount * 8L
    val columns = header.columnWidths.map { width ->
      val start = nextColumn
      nextColumn += width * header.rowCount.toLong()
      start.toInt()
    }
    if (nextColumn != length.toLong()) return null
    return Table(header, bytes, blockStart, columns)
  }

  /** 行号表头绑定构建 UUID，并记录二分索引和各列的宽度。 */
  @Serializable
  private data class Header(
    val version: Int,
    val uuid: String,
    val files: List<String>,
    val unit: Int,
    val blockCount: Int,
    val rowCount: Int,
    val columnWidths: List<Int>,
  )

  /** 用块索引和分列数据分别定位地址区间，不为每条地址创建对象。 */
  private class Table(
    private val header: Header,
    private val bytes: ByteArray,
    private val blockStart: Int,
    private val columns: List<Int>,
  ) {
    val unit: ULong get() = header.unit.toULong()

    /** 二分定位含该地址的区间，区间间的空隙保留原栈帧。 */
    fun find(address: ULong): String? {
      var low = 0
      var high = header.blockCount
      while (low < high) {
        val mid = (low + high) / 2
        if (blockAddress(mid) <= address) low = mid + 1 else high = mid
      }
      if (low == 0) return null
      val relative = address - blockAddress(low - 1)
      val first = bytes.word(blockStart + (low - 1) * 8 + 4)
      val end = if (low < header.blockCount) bytes.word(blockStart + low * 8 + 4) else header.rowCount
      if (first !in 0..<end || end > header.rowCount) return null
      low = first
      high = end
      while (low < high) {
        val mid = (low + high) / 2
        if (value(0, mid).toULong() <= relative) low = mid + 1 else high = mid
      }
      val row = low - 1
      if (row < first || relative >= value(0, row).toULong() + value(1, row).toULong()) return null
      val file = header.files.getOrNull(value(2, row)) ?: return null
      val line = value(3, row)
      return if (line > 0) "$file:$line" else null
    }

    private fun blockAddress(index: Int): ULong = bytes.word(blockStart + index * 8).toUInt().toULong()

    /** 同一列的相邻字节平面间隔整列记录，按小端顺序读取指定记录。 */
    private fun value(column: Int, row: Int): Int {
      var result = 0
      repeat(header.columnWidths[column]) { index ->
        val offset = columns[column] + index * header.rowCount + row
        result = result or ((bytes[offset].toInt() and 0xff) shl (index * 8))
      }
      return result
    }
  }
}

/** 提供当前 Kotlin 镜像的稳定地址，供 dladdr 查找加载位置。 */
private fun crashImageAnchor() = Unit

/** 读取分列文件中未对齐的小端 32 位字段。 */
private fun ByteArray.word(offset: Int): Int {
  var result = 0
  repeat(4) { index ->
    result = result or ((this[offset + index].toInt() and 0xff) shl (index * 8))
  }
  return result
}
