package com.cyxbs.components.base.crash

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 验证分列布局中的固定行号、递增行号和重叠区间。 */
class AndroidCrashSourceLinesTest {
  /** 模拟 R8 生成的两个方法，独立写出索引、字节宽度和各列的数据。 */
  private fun fixture(): AndroidCrashLines {
    val buffer = ByteArrayOutputStream()
    DataOutputStream(GZIPOutputStream(buffer)).use { table ->
      table.writeUTF("CYXBS_R8_LINES_2")
      table.writeUTF("mapping")
      table.writeByte(2)
      table.writeUTF("MobileHomePage.kt")
      table.writeUTF("SchedulePage.kt")
      table.writeByte(2)
      table.writeUTF("a")
      table.writeByte(1)
      table.writeUTF("y")
      table.writeByte(2)
      table.writeUTF("b")
      table.writeByte(1)
      table.writeUTF("c")
      table.writeByte(2)
      table.writeByte(4)
      table.write(byteArrayOf(1, 1, 1, 2)) // 各列的字节宽度。
      table.write(byteArrayOf(1, 24, 4, 9)) // 混淆起始行。
      table.write(byteArrayOf(22, 3, 6, 3)) // 区间跨度。
      table.write(byteArrayOf(0, 0, 1, 0)) // 文件编号。
      // 原始行号乘二，最低位表示能否随混淆行号递增。低、高字节分别成列。
      for (line in listOf(182, 384, 361, 160)) table.writeByte(line)
      table.write(byteArrayOf(0, 1, 1, 0))
    }
    return AndroidCrashLines.read(buffer.toByteArray().inputStream())
  }

  /** 匹配方法切片后直接定位同一行，冲突和其他构建的报告不补位置。 */
  @Test
  fun resolvesOnlyUnambiguousSourceLines() {
    val table = fixture()
    assertEquals("MobileHomePage.kt:91", table.resolve("mapping", "a", "y", 20))
    assertEquals("MobileHomePage.kt:192", table.resolve("mapping", "a", "y", 24))
    assertEquals("SchedulePage.kt:181", table.resolve("mapping", "b", "c", 5))
    assertEquals("MobileHomePage.kt:80", table.resolve("mapping", "b", "c", 11))
    assertNull(table.resolve("mapping", "b", "c", 9))
    assertNull(table.resolve("mapping", "a", "y", 28))
    assertNull(table.resolve("different", "a", "y", 20))
  }
}
