package com.cyxbs.ci.mock

import android.content.Intent
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.io.File
import java.util.regex.Pattern

/** 在 Android 模拟器上验证整学期、抽样周和课程详情。 */
class CourseFlowTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val device = UiDevice.getInstance(instrumentation)

  /** 在 Runner 关闭被测 Activity 前保存失败现场，避免 adb 只能截到桌面。 */
  @get:Rule
  val failureReport: TestWatcher = object : TestWatcher() {
    /** 各项采集互不影响，失败时保留原始断言，由宿主机补采。 */
    override fun failed(e: Throwable, description: Description) {
      val directory = instrumentation.targetContext.externalCacheDir ?: return
      runCatching { device.takeScreenshot(File(directory, "failure.png")) }
      runCatching {
        val activities = device.executeShellCommand("dumpsys activity activities")
        File(directory, "failure.txt").writeText(activities.lineSequence()
          .filter { it.contains("ResumedActivity", ignoreCase = true) }
          .joinToString("\n"))
      }
      runCatching { device.dumpWindowHierarchy(File(directory, "failure.xml")) }
    }
  }

  /** 点击实际页面，等待目标控件出现后再执行下一步。 */
  @Test
  fun loginAndBrowseCourses() {
    val context = instrumentation.targetContext
    val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    val consent = By.text("同意并继续")
    var button = device.wait(Until.findObject(consent), 5_000L)
    // Mock 测试前执行了 pm clear，系统可能再次显示更新检查时已关闭的兼容提示。
    if (button == null && dismissPageSizeWarning()) {
      button = device.wait(Until.findObject(consent), 5_000L)
    }
    (button ?: find(By.desc("同意用户协议和隐私政策"))).click()
    val input = By.clazz("android.widget.EditText")
    find(input)
    val fields = device.findObjects(input).sortedBy { it.visibleBounds.top }
    check(fields.size == 2) { "登录页预期有学号和密码两个输入框" }
    fields.first().setText(requireNotNull(InstrumentationRegistry.getArguments().getString("mockTestStudent")))
    fields.last().setText("000000")
    find(By.text("登 录")).click()

    val preview = find(By.text(Pattern.compile("今天和明天都没课咯～|样例课程 [0-9]{2}")))
    val header = preview.visibleCenter
    // 上推现有课表摘要打开课表，按屏幕比例滑动以适应不同模拟器尺寸。
    device.swipe(header.x, header.y, header.x, device.displayHeight / 3, 30)
    val weekTitle = find(By.text(Pattern.compile("整学期|第.+周")))
    if (weekTitle.text != "第六周") find(By.text("回到本周")).click()
    waitForWeek("第六周")

    // 这门周五课程只出现在双周，用教室一起定位以区别同名的周三课程。
    val evenWeekCourse = By.descContains("样例课程 05，教学楼 109")
    for (page in listOf("第五周", "第四周", "第三周", "第二周", "第一周", "整学期")) {
      swipeCoursePage(page, earlier = true)
      when (page) {
        "第二周" -> find(evenWeekCourse)
        "第一周" -> {
          find(By.descContains("样例课程 03"))
          check(device.wait(Until.gone(evenWeekCourse), 20_000L) == true) { "第一周不应出现双周课程" }
        }
        "整学期" -> {
          find(evenWeekCourse)
          // 这门课从第九周开始，用它确认整学期包含未抽查周的课。
          find(By.descContains("样例课程 09"))
        }
      }
    }

    find(By.text("回到本周")).click()
    waitForWeek("第六周")
    find(By.descContains("样例课程 01"))
    swipeCoursePage("第七周", earlier = false)
    // 第六周和第七周有同名同教室的课，先等双周课退出，再定位第七周课卡。
    check(device.wait(Until.gone(evenWeekCourse), 20_000L) == true) { "第七周仍显示双周课" }
    val course = By.desc("样例课程 01，教学楼 101").clickable(true)
    settledObject(course).click(100)
    // 翻页收尾时首次点击可能被滑动手势消耗。仅在仍停留于第七周且未打开详情时重试一次。
    if (!device.wait(Until.hasObject(By.text("课程类型")), 3_000L) && device.hasObject(By.text("第七周"))) {
      settledObject(course).click(100)
    }
    find(By.text("教学楼 101"))
    // 同名课程分周更换教师，核对详情来自第七周。
    find(By.text("测试教师 03"))
  }

  /** 只在 Android 的 16 KB 兼容提示中点击“不再提示”，返回是否已点击。 */
  private fun dismissPageSizeWarning(): Boolean {
    if (!device.hasObject(By.pkg("android").res("android:id/alertTitle").text("Android App Compatibility"))) return false
    if (!device.hasObject(By.pkg("android").res("android:id/message").textContains("16 KB compatible"))) return false
    val button = device.findObject(By.pkg("android").res("android:id/button1").text("Don't Show Again"))
      ?: return false
    button.click()
    return true
  }

  /** 手势只切换一页，等目标周次停稳后再执行下一次操作。 */
  private fun swipeCoursePage(expectedTitle: String, earlier: Boolean) {
    val left = device.displayWidth / 5
    val right = device.displayWidth * 4 / 5
    val middle = device.displayHeight / 2
    device.swipe(if (earlier) left else right, middle, if (earlier) right else left, middle, 36)
    waitForWeek(expectedTitle)
  }

  /** 周次标题在翻页中途就会变化，需等跟随页面移动的星期栏停稳。 */
  private fun waitForWeek(expectedTitle: String) {
    find(By.text(expectedTitle))
    settledObject(By.text("周三"))
  }

  /** 连续两次看到同一位置的控件后返回，避免使用滑动途中的旧坐标。 */
  private fun settledObject(selector: BySelector): UiObject2 {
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
  private fun find(selector: BySelector): UiObject2 =
    checkNotNull(device.wait(Until.findObject(selector), 20_000L)) {
      "等待控件超时：$selector"
    }
}
