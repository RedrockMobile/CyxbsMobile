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

  /** 课表浮层会遮挡其下方的无障碍树，优先按文字定位，仅首页入口使用相对坐标。 */
  fun homeEntry(label: String, heightInWidths: Double) {
    val target = By.text(label)
    if (device.hasObject(target)) tap(target)
    else device.click(device.displayWidth / 5, (device.displayWidth * heightInWidths).toInt())
  }

  /** 从当前窗口读取 Compose 的 testTag，无需在正式包里映射 Android 资源 ID。 */
  private fun AccessibilityNodeInfo.findTag(tag: String): Rect? {
    // Compose 只提前声明可用的扩展字段，必须显式请求才会把 testTag 写入 extras。
    val key = "androidx.compose.ui.semantics.testTag"
    if (isVisibleToUser && key in availableExtraData && refreshWithExtraData(key, Bundle()) &&
      extras.getCharSequence(key) == tag) {
      return Rect().also { getBoundsInScreen(it) }.takeUnless { it.isEmpty }
    }
    // 底栏绘制在课表上方，从最后一个子节点开始找，避免每次都遍历课表网格。
    for (i in childCount - 1 downTo 0) getChild(i)?.findTag(tag)?.let { return it }
    return null
  }

  /** 允许布局取整带来的少量像素偏差，不放宽业务用例对课表坐标的断言。 */
  private fun Rect.isStableAfter(previous: Rect?): Boolean = previous != null &&
    abs(left - previous.left) <= 2 && abs(right - previous.right) <= 2 &&
    abs(top - previous.top) <= 2 && abs(bottom - previous.bottom) <= 2

  /** 每次轮询重读窗口，连续两次位置稳定才使用坐标，避免在转场中点击。 */
  fun waitForTag(tag: String): Rect {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    var previous: Rect? = null
    return checkNotNull(device.wait(Condition<UiDevice, Rect?> {
      val bounds = automation.rootInActiveWindow?.findTag(tag)
      val settled = bounds != null && bounds.isStableAfter(previous)
      previous = bounds
      bounds.takeIf { settled }
    }, UI_TIMEOUT_MS)) { "控件未停稳：$tag" }
  }

  /** 课表抽屉收起后，等整条底栏回到原位再操作首页。 */
  fun waitForHomeNav(): Rect = waitForTag("home_bottom_nav")

  /** 上拉固定在底栏上方的摘要，兼容摘要被事务占用。 */
  fun openWeek() {
    val bar = waitForHomeNav()
    val x = device.displayWidth / 2
    device.swipe(x, bar.centerY() - device.displayWidth / 6, x, device.displayHeight / 3, 32)
    val title = find(By.text(Pattern.compile("整学期|第.+周")))
    if (title.text != "第六周") tap(By.text("回到本周"))
    waitForWeek("第六周")
  }

  /** 等待旧弹层退出后再操作下一层。 */
  fun gone(selector: BySelector) {
    check(device.wait(Until.gone(selector), UI_TIMEOUT_MS)) { "仍显示 $selector" }
  }

  /** 手势只切换一页，等目标周次停稳后再执行下一次操作。 */
  fun swipeCoursePage(expectedTitle: String, earlier: Boolean) {
    val left = device.displayWidth / 5
    val right = device.displayWidth * 4 / 5
    val middle = device.displayHeight / 2
    device.swipe(if (earlier) left else right, middle, if (earlier) right else left, middle, 36)
    waitForWeek(expectedTitle)
  }

  /** 周次标题在翻页中途就会变化，需等跟随页面移动的星期栏停稳。 */
  fun waitForWeek(expectedTitle: String) {
    find(By.text(expectedTitle))
    settledObject(By.text("周三"))
  }

  /** 直接点击最后一次采样的中心，避免 Compose 重组后再次访问已失效的节点。 */
  fun tap(selector: BySelector) {
    val bounds = stableTarget(selector).second
    check(device.click(bounds.centerX(), bounds.centerY())) { "未能发送点击：$selector" }
  }

  /** 需要读取文字或计算手势起点时，使用最后一次采样的控件。 */
  fun settledObject(selector: BySelector): UiObject2 = stableTarget(selector).first

  /** 连续两次看到控件可用且可见区域稳定后返回，重组时丢弃已失效的采样。 */
  private fun stableTarget(selector: BySelector): Pair<UiObject2, Rect> {
    var previous: Rect? = null
    return checkNotNull(device.wait(Condition<UiDevice, Pair<UiObject2, Rect>?> {
      try {
        val target = it.findObject(selector)
        val bounds = target?.takeIf { it.isEnabled }?.visibleBounds?.takeUnless { it.isEmpty }
        val result = if (target != null && bounds != null && bounds.isStableAfter(previous)) target to bounds else null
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
