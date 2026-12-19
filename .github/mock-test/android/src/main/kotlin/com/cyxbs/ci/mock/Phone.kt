package com.cyxbs.ci.mock

import android.graphics.Rect
import androidx.test.uiautomator.*
import androidx.test.platform.app.InstrumentationRegistry
import java.util.regex.Pattern
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 共用模拟器操作。仅在测试进程内访问本次运行的临时后端。 */
internal class Phone(val device: UiDevice) {
  val plan by lazy { control("plan") }

  /** 控制接口只改变临时服务端状态，不能直接写入应用本地数据库。 */
  fun control(action: String): JSONObject {
    val base = InstrumentationRegistry.getArguments().getString("mockTestBaseUrl")
    val connection = URL("$base/__test/$action").openConnection() as HttpURLConnection
    connection.connectTimeout = 3000
    connection.readTimeout = 3000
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
    }, 15_000)) { "同步结果异常，预期 $title / $note，实际 $state" }
  }

  /** 课表浮层会遮挡其下方的无障碍树，优先按文字定位，仅首页入口使用相对坐标。 */
  fun homeEntry(label: String, heightInWidths: Double) {
    val target = device.findObject(By.text(label))
    if (target != null) target.click()
    else device.click(device.displayWidth / 5, (device.displayWidth * heightInWidths).toInt())
  }

  /** 上拉固定在底栏上方的摘要，兼容摘要被事务占用。 */
  fun openWeek() {
    val tab = settledObject(By.text(Pattern.compile("我的|Profile"))).visibleCenter
    val x = device.displayWidth / 2
    device.swipe(x, tab.y - device.displayWidth / 6, x, device.displayHeight / 3, 32)
    val title = find(By.text(Pattern.compile("整学期|第.+周")))
    if (title.text != "第六周") find(By.text("回到本周")).click()
    waitForWeek("第六周")
  }

  /** 等待旧弹层退出后再操作下一层。 */
  fun gone(selector: BySelector) {
    check(device.wait(Until.gone(selector), 10000)) { "仍显示 $selector" }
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

  /** 连续两次看到同一位置的控件后返回，避免使用滑动途中的旧坐标。 */
  fun settledObject(selector: BySelector): UiObject2 {
    var previous: Rect? = null
    return checkNotNull(device.wait(Condition<UiDevice, UiObject2?> {
      val target = it.findObject(selector)
      val bounds = target?.visibleBounds
      val settled = bounds != null && bounds == previous
      previous = bounds
      target.takeIf { settled }
    }, 20_000L)) { "切周后控件未停稳：$selector" }
  }

  /** 控件超时只输出选择器，完整层级由失败附件提供。 */
  fun find(selector: BySelector): UiObject2 =
    checkNotNull(device.wait(Until.findObject(selector), 20_000L)) {
      "等待控件超时：$selector"
    }
}
