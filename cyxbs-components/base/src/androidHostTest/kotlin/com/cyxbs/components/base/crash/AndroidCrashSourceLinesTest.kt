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

  /** 混淆帧隐藏映射 ID，源码帧和 cause 中的行号仍可直接定位。 */
  @Test fun androidPreviewKeepsSourceLocationsAndCauses() {
    val report = """
      java.lang.RuntimeException: 测试异常
          at com.example.Home.open(MobileHomePage.kt:192)
      Caused by: java.lang.IllegalArgumentException: 参数错误
          at a.b.c(r8-map-id-c012cb75:20)
          at x.y(SourceFile:42)
          at java.lang.Thread.run(Thread.java:84)
          ... 2 more
    """.trimIndent()
    assertEquals(
      """
        java.lang.RuntimeException: 测试异常
        ...Home.open
          ↳ MobileHomePage.kt:192
        Caused by: java.lang.IllegalArgumentException: 参数错误
        ...b.c(...)
        ...x.y(...)
        ...Thread.run
          ↳ Thread.java:84
            ... 2 more
      """.trimIndent(),
      formatAndroidCrashStack(report) { _, _, _, _ -> null },
    )
  }

  /** 命中的混淆帧下一行显示源码位置，独立计算 Dialog 触发来源的五帧限制。 */
  @Test fun androidPreviewShowsRestoredLocationOnNextLine() {
    val frame = "    at a.b.c(r8-map-id-test:20)"
    val report = "类型：Kotlin\n版本：1.0 (1)\n\n测试异常\n$frame" + dialogOriginSeparator + List(6) { frame }.joinToString("\n")
    val preview = crashReportPreview(report, CrashStackFormatter { stack, _ ->
      formatAndroidCrashStack(stack) { mapId, owner, method, line ->
        assertEquals(listOf("test", "a.b", "c", 20), listOf(mapId, owner, method, line))
        "MobileHomePage.kt:91"
      }
    })
    val shownFrame = "...b.c(...)\n  ↳ MobileHomePage.kt:91"
    assertEquals(
      "测试异常\n$shownFrame" + dialogOriginSeparator + List(5) { shownFrame }.joinToString("\n"),
      preview.stack,
    )
  }
}
