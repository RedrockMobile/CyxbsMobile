package com.cyxbs.ci.mock

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.*
import androidx.test.platform.app.InstrumentationRegistry
import java.util.regex.Pattern
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/** UI 和同步条件满足即继续，只给繁忙的模拟器放宽等待上限。 */
internal const val UI_TIMEOUT_MS = 30_000L

/** 共用模拟器操作。仅在测试进程内访问本次运行的临时后端。 */
internal class Phone(val device: UiDevice) {
  val plan by lazy { control("plan") }

  /** 控制接口只改变临时服务端状态，不能直接写入应用本地数据库。 */
  fun control(action: String): JSONObject {
    val base = InstrumentationRegistry.getArguments().getString("mockTestBaseUrl")
    val connection = URL("$base/__test/$action").openConnection() as HttpURLConnection
    connection.connectTimeout = 10_000
    connection.readTimeout = 10_000
    connection.requestMethod = if (action == "plan") "GET" else "POST"
    return try {
      JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

  /** 等待同步真正完成，禁止只靠本地乐观更新判断成功。 */
  fun awaitServer(title: String? = null, note: String? = null, failed: Boolean = false) {
    var state = JSONObject()
    check(device.wait(Condition<UiDevice, Boolean> {
      state = control("state")
      val rows = state.getJSONArray("records")
      when {
        failed -> state.getInt("failed") > 0
        title == null -> rows.length() == 0
        rows.length() != 1 -> false
        else -> {
          val row = rows.getJSONObject(0)
          row.getJSONObject("title").getString("data") == title &&
            (note == null || row.getJSONObject("description").getString("data") == note)
        }
      }
    }, UI_TIMEOUT_MS)) { "同步结果异常，预期 $title / $note，实际 $state" }
  }

  /** Compose 按需提供 testTag，不需要把它映射成 Android 资源 ID。 */
  private fun AccessibilityNodeInfo.hasTag(tag: String): Boolean {
    val key = "androidx.compose.ui.semantics.testTag"
    return key in availableExtraData && refreshWithExtraData(key, Bundle()) && extras.getCharSequence(key) == tag
  }

  /** 每轮从当前窗口找目标，优先检查绘制在上层的节点，避免沿用转场前的旧节点。 */
  private fun AccessibilityNodeInfo.findNode(matches: AccessibilityNodeInfo.() -> Boolean): AccessibilityNodeInfo? {
    if (isVisibleToUser && matches()) return this
    for (i in childCount - 1 downTo 0) getChild(i)?.findNode(matches)?.let { return it }
    return null
  }

  /** 允许布局取整带来的少量像素偏差，不放宽业务用例对课表坐标的断言。 */
  private fun Rect.isStableAfter(previous: Rect?): Boolean = previous != null &&
    abs(left - previous.left) <= 2 && abs(right - previous.right) <= 2 &&
    abs(top - previous.top) <= 2 && abs(bottom - previous.bottom) <= 2

  /** 等目标停稳。文字和操作分属不同节点时，点击由最近的可点击父节点处理。 */
  private fun awaitNode(
    label: String,
    clickable: Boolean,
    matches: AccessibilityNodeInfo.() -> Boolean,
  ): AccessibilityNodeInfo {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    var previous: Rect? = null
    return checkNotNull(device.wait(Condition<UiDevice, AccessibilityNodeInfo?> {
      val match = automation.rootInActiveWindow?.findNode(matches)
      val target = if (clickable) {
        generateSequence(match) { it.parent }.firstOrNull { it.isClickable }
          ?.takeIf { it.isEnabled && it.isVisibleToUser }
      } else match
      val bounds = target?.let { Rect().also(it::getBoundsInScreen) }?.takeUnless { it.isEmpty }
      val settled = bounds != null && bounds.isStableAfter(previous)
      previous = bounds
      target.takeIf { settled }
    }, UI_TIMEOUT_MS)) { "控件未就绪：$label" }
  }

  /** 直接触发控件的无障碍动作，避免键盘和转场截走触摸。业务提交只执行一次。 */
  private fun activate(label: String, matches: AccessibilityNodeInfo.() -> Boolean) {
    val target = awaitNode(label, clickable = true, matches)
    check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "控件未接受点击：$label" }
  }

  fun tapTag(tag: String) = activate(tag) { hasTag(tag) }
  fun tapText(label: String) = activate(label) { text?.toString() == label }
  fun tapDesc(label: String) = activate(label) { contentDescription?.toString() == label }

  /** 弹窗和底页提供同一操作时，每轮只查当前活动窗口，避免等待已被弹窗遮住的底页控件。 */
  fun tapTextOrDesc(buttonText: String, description: String) = activate("$buttonText 或 $description") {
    text?.toString() == buttonText || contentDescription?.toString() == description
  }

  /** 只向指定标识的可编辑控件写入，避免输入框换行或键盘弹出后把值写到其他字段。 */
  fun fillField(tag: String, value: String) {
    val field = awaitNode(tag, clickable = false) { isEditable && isEnabled && hasTag(tag) }
    val args = Bundle().apply {
      putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
    }
    check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { "输入框未接收文本：$tag" }
  }

  /** 读取停稳后的实际控件区域，供布局检查和拖动使用。 */
  fun boundsOf(tag: String): Rect {
    val node = awaitNode(tag, clickable = false) { hasTag(tag) }
    return Rect().also { node.getBoundsInScreen(it) }
  }

  /** 等标识对应的面板控件退出，不能把窗口暂时不可用当成退出成功。 */
  fun goneTag(tag: String) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    check(device.wait(Condition<UiDevice, Boolean> {
      val root = automation.rootInActiveWindow ?: return@Condition false
      root.findNode { hasTag(tag) } == null
    }, UI_TIMEOUT_MS)) { "仍显示 $tag" }
  }

  /** 课表抽屉收起后，等整条底栏回到原位再操作首页。 */
  fun waitForHomeNav() {
    boundsOf("home_bottom_nav")
  }

  /** 抽屉标题栏自带展开动作，摘要显示事务或课程均可打开。 */
  fun openWeek() {
    waitForHomeNav()
    tapTag("home_course_header")
    val title = find(By.text(Pattern.compile("整学期|第.+周")))
    if (title.text != "第六周") tapText("回到本周")
    waitForWeek("第六周")
  }

  /** 等待旧弹层退出后再操作下一层。 */
  fun gone(selector: BySelector) {
    check(device.wait(Until.gone(selector), UI_TIMEOUT_MS)) { "仍显示 $selector" }
  }

  /** 手势只切换一页，等目标周次停稳后再执行下一次操作。 */
  fun swipeCoursePage(expectedTitle: String, earlier: Boolean) {
    val pager = boundsOf("course_week_pager")
    val left = pager.left + pager.width() / 5
    val right = pager.right - pager.width() / 5
    val middle = pager.centerY()
    check(device.swipe(if (earlier) left else right, middle, if (earlier) right else left, middle, 36))
    waitForWeek(expectedTitle)
  }

  /** 周次标题在翻页中途就会变化，需等跟随页面移动的星期栏停稳。 */
  fun waitForWeek(expectedTitle: String) {
    find(By.text(expectedTitle))
    settledObject(By.text("周三"))
  }

  /** 富文本链接和组合条件用 UI Automator 操作匹配到的控件，不再手动换算触摸点。 */
  fun tap(selector: BySelector) = settledObject(selector).click()

  /** 连续两次看到控件可用且可见区域稳定后返回，重组时丢弃已失效的采样。 */
  fun settledObject(selector: BySelector): UiObject2 {
    var previous: Rect? = null
    return checkNotNull(device.wait(Condition<UiDevice, UiObject2?> {
      try {
        val target = it.findObject(selector)
        val bounds = target?.takeIf { it.isEnabled }?.visibleBounds?.takeUnless { it.isEmpty }
        val result = if (target != null && bounds != null && bounds.isStableAfter(previous)) target else null
        previous = bounds
        result
      } catch (_: StaleObjectException) {
        previous = null
        null
      }
    }, UI_TIMEOUT_MS)) { "控件未停稳：$selector" }
  }

  /** 控件超时只输出选择器，完整层级由失败附件提供。 */
  fun find(selector: BySelector): UiObject2 =
    checkNotNull(device.wait(Until.findObject(selector), UI_TIMEOUT_MS)) {
      "等待控件超时：$selector"
    }
}
