package com.cyxbs.components.base.crash

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cyxbs.components.config.Platform
import com.cyxbs.components.config.compose.theme.AppColor
import com.cyxbs.components.config.compose.theme.LocalAppColors
import com.cyxbs.components.navigation.AppNavArgument
import com.cyxbs.components.navigation.encodeToUrl
import com.cyxbs.components.utils.utils.get.getAppVersionCode
import com.cyxbs.components.utils.utils.get.getAppVersionName
import com.g985892345.provider.cyxbsmobile.cyxbscomponents.base.BaseKtProviderInitializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证弹窗的复制、关闭和导航恢复行为，使用内存剪贴板。 */
class CrashReportDialogTest {
  @get:Rule val compose = createComposeRule()
  private val text = "测试异常\n at example.onClick(MobileHomePage.kt:192)" + dialogOriginSeparator +
    (1..7).joinToString("\n") { "    at com.example.Dialog.show$it(Dialog.kt:$it)" }
  private var dismissed = false
  private var copiedText: String? = null

  /** 模拟平台剪贴板的写入结果，弹窗按钮仍走实际的点击流程。 */
  private fun show(copySuccessful: Boolean) {
    compose.setContent {
      CompositionLocalProvider(LocalAppColors provides AppColor()) {
        CrashReportContent(
          report = text,
          onDismiss = { dismissed = true },
          copyText = { value, result ->
            copiedText = value
            result(copySuccessful)
          },
        )
      }
    }
  }

  /** 版本显示在黄字和堆栈之间，复制时带上版本和完整报告，弹窗仍可手动关闭。 */
  @Test fun copyAndClose() {
    show(copySuccessful = true)
    val preview = crashReportPreview(text, Platform.Desktop).stack
    assertTrue(preview.endsWith("...Dialog.show5\n  ↳ Dialog.kt:5"))
    assertFalse(preview.contains("Dialog.show6"))
    val version = "版本：${getAppVersionName()} (${getAppVersionCode()})"
    compose.onNodeWithText("截图请尽量包含红色的源码行号\n$version\n$preview", substring = true).assertExists()
    compose.onNodeWithText("复制信息").performClick()
    assertEquals("$version\n\n$text", copiedText)
    assertFalse(dismissed)
    compose.onNodeWithText("关闭").performClick()
    assertTrue(dismissed)
  }

  /** Desktop 栈帧简写包名和模块名，只在有源码位置时换行展示。 */
  @Test fun desktopPreviewShortensCallsAndShowsSourceOnNextLine() {
    val lambda = "HomeKt.open\$lambda\$0"
    val report = """
      java.lang.RuntimeException: 测试异常
          at com.example.$lambda(Home.kt:192)
      Caused by: java.lang.IllegalArgumentException: 参数错误
          at com.example.Course.load(Course.kt)
          at java.base/java.lang.Thread.run(Thread.java:84)
          at com.example.Native.call(Native Method)
    """.trimIndent()
    assertEquals(
      """
        java.lang.RuntimeException: 测试异常
        ...$lambda
          ↳ Home.kt:192
        Caused by: java.lang.IllegalArgumentException: 参数错误
        ...Course.load(Course.kt)
        ...Thread.run
          ↳ Thread.java:84
        ...Native.call(Native Method)
      """.trimIndent(),
      crashReportPreview(report, Platform.Desktop).stack,
    )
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
        ...Home.open(MobileHomePage.kt:192)
        Caused by: java.lang.IllegalArgumentException: 参数错误
        ...b.c(...)
        ...x.y(...)
        ...Thread.run(Thread.java:84)
            ... 2 more
      """.trimIndent(),
      crashReportPreview(report, Platform.Android).stack,
    )
  }

  /** 命中的混淆帧下一行显示源码位置，独立计算 Dialog 触发来源的五帧限制。 */
  @Test fun androidPreviewShowsRestoredLocationOnNextLine() {
    val frame = "    at a.b.c(r8-map-id-test:20)"
    val report = "测试异常\n$frame" + dialogOriginSeparator + List(6) { frame }.joinToString("\n")
    val preview = crashReportPreview(report, Platform.Android) { mapId, owner, method, line ->
      assertEquals(listOf("test", "a.b", "c", 20), listOf(mapId, owner, method, line))
      "MobileHomePage.kt:91"
    }
    val shownFrame = "...b.c(...)\n  ↳ MobileHomePage.kt:91"
    assertEquals(
      "测试异常\n$shownFrame" + dialogOriginSeparator + List(5) { shownFrame }.joinToString("\n"),
      preview.stack,
    )
  }

  /** iPhone 的旧报告保留崩溃时的版本，复制时直接使用已有版本的报告原文。 */
  @Test fun iosPreviewStartsWithExceptionMessage() {
    val message = "kotlin.IllegalArgumentException: an occurrence can be completed only when its parent belongs to todo"
    val stack = "$message\n    at 4   掌上重邮.debug.dylib   0x103765de3   kfun:example#expand() + 12\n    ↳ RecurrenceEngine.kt:62"
    val report = "类型：Kotlin/Native\n版本：7.0.0 (94)\n时间：2026-12-02\n主程序UUID：FBDE880B\n主程序加载地址：0x102b0c000\n\n$stack"
    val preview = crashReportPreview(report, Platform.IOS)
    assertEquals(message, preview.title)
    assertEquals(stack, preview.stack)
    assertEquals("版本：7.0.0 (94)", preview.versionLine)
    assertEquals(report, preview.reportForCopy(report))
  }

  /** 浏览器拒绝写入时保留报告供用户重试。 */
  @Test fun failedCopyRetainsReport() {
    show(copySuccessful = false)
    compose.onNodeWithText("复制信息").performClick()
    assertFalse(dismissed)
    compose.onNodeWithText("关闭").performClick()
    assertTrue(dismissed)
  }

  /** 导航恢复时保留完整报告，缺少必填正文时解码失败。 */
  @Test fun savedRouteRetainsReport() {
    val route = CrashDialogNavArgument(text)
    val saved = Json.encodeToString(CrashDialogNavArgument.serializer(), route)
    assertEquals(text, Json.decodeFromString(CrashDialogNavArgument.serializer(), saved).report)
    assertFailsWith<SerializationException> { Json.decodeFromString(CrashDialogNavArgument.serializer(), "{}") }
  }

  /** cyxbs 入口从链接还原报告，包括中文和换行。 */
  @Test fun deepLinkDecodesReport() {
    BaseKtProviderInitializer.tryInitKtProvider()
    val link = CrashDialogNavArgument(text).encodeToUrl()
    val route = AppNavArgument.decodeFromUrl(link.toString()) as CrashDialogNavArgument
    assertEquals(text, route.report)
  }
}
