package com.cyxbs.ci.mock

import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import java.io.File
import java.util.regex.Pattern
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** 按宿主机指定的阶段执行，跨阶段保留账号和本地日程。 */
class AppFlowTest {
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

  private val phone = Phone(device)
  private val schedules = ScheduleFlow(phone)

  /** 每一阶段都从正式包的启动 Activity 进入。 */
  @Before
  fun start() {
    val context = instrumentation.targetContext
    val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }

  /** 不登录或接受隐私协议，等首次启动界面就绪再触发真实更新。 */
  @Test
  fun update() {
    awaitFirstLaunch()
    UpdateFlow(phone).verify()
  }

  /** Mock 分组先清数据登录，再按临时后端选定的场景顺序操作。 */
  @Test
  fun exercise() = with(phone) {
    awaitFirstLaunch()
    login()
    val cases = plan.getJSONArray("cases")
    for (i in 0 until cases.length()) {
      val name = cases.getString(i)
      println("UI 场景 $name")
      when (name) {
        "relogin" -> relogin()
        "courses" -> CourseFlow(phone).verify()
        "todo" -> schedules.todo()
        "affair" -> schedules.affair()
        "sync" -> verifyNetworkRecovery()
        else -> error(name)
      }
    }
  }

  /** 课表组验证退出再登录，日程组独立登录。 */
  private fun relogin() = with(phone) {
    val mine = waitForTag("home_nav_mine")
    device.click(mine.centerX(), mine.centerY())
    // 等「我的」页的设置行实际进入窗口，避免在转场中误点发现页的邮子清单。
    val settings = waitForTag("mine_settings")
    device.click(settings.centerX(), settings.centerY())
    // 设置页转场期间文字可能已经出现，等实际可点的按钮位置停稳再触发网络检查。
    tap(By.clickable(true).hasDescendant(By.text("退出登录")))
    find(By.text("是否退出登录？"))
    tap(By.text("确定"))
    login()
  }

  /** 仅在临时模拟器断开系统网络。adb reverse 仍能访问本机，因此同时让日程接口拒绝写入。
   * 恢复后先在原进程检查补传，不能让下一次冷启动的同步掩盖网络回调失效。
   */
  private fun verifyNetworkRecovery() = with(phone) {
    val network = instrumentation.targetContext.getSystemService(ConnectivityManager::class.java)
    check(device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1") { "只允许切换模拟器网络" }
    check(device.executeShellCommand("settings get global airplane_mode_on").trim() == "0")
    try {
      control("offline")
      device.executeShellCommand("cmd connectivity airplane-mode enable")
      check(device.wait(Condition<UiDevice, Boolean> { network.activeNetwork == null }, UI_TIMEOUT_MS)) { "模拟器未断网" }
      schedules.create("offline", "Local")
      awaitServer(failed = true)
      control("online")
    } finally {
      device.executeShellCommand("cmd connectivity airplane-mode disable")
    }
    awaitServer("Local", "Original")
  }

  /** 恢复后冷启动，确认离线新增已上传。远端改备注，本地离线改标题。 */
  @Test
  fun recover() = with(phone) {
    openWeek()
    awaitServer("Local")
    control("offline")
    control("remote")
    schedules.edit("Local", "Revised")
    awaitServer(failed = true)
    control("online")
    Unit
  }

  /** 再次同步后界面和后端必须同时包含两次独立修改。 */
  @Test
  fun merge() = with(phone) {
    openWeek()
    awaitServer("Revised", "RemoteNote")
    tap(By.desc("Revised，RemoteNote"))
    find(By.text("RemoteNote"))
    schedules.delete()
  }

  /** 首次登录和退出重登都等待表单就绪，只提交一次，再分别检查登录响应和首页数据。 */
  private fun login() = with(phone) {
    val consent = By.text("同意并继续")
    // 重登可能只有协议勾选框，任一入口出现就继续，避免每次等满弹窗超时。
    val agreement = By.desc("同意用户协议和隐私政策")
    val entry = checkNotNull(device.wait(Condition<UiDevice, BySelector?> {
      when {
        it.hasObject(consent) -> consent
        it.hasObject(agreement) -> agreement
        else -> null
      }
    }, UI_TIMEOUT_MS)) { "未显示登录协议入口" }
    tap(entry)
    if (entry === consent) gone(consent)
    val input = By.clazz("android.widget.EditText")
    find(input)
    val fields = device.findObjects(input).sortedBy { it.visibleBounds.top }
    check(fields.size == 2) { "登录页预期有学号和密码两个输入框" }
    val student = requireNotNull(InstrumentationRegistry.getArguments().getString("mockTestStudent"))
    val password = "000000"
    fields.first().setText(student)
    fields.last().setText(password)
    // Compose 异步更新输入状态，密码末位会从明文变为圆点，只核对输入长度。
    find(By.clazz("android.widget.EditText").text(student))
    find(By.clazz("android.widget.EditText").text(Pattern.compile(".{${password.length}}")))
    val login = By.text("登 录")
    tap(By.clickable(true).hasDescendant(login))
    // 提交后登录动画会隐藏按钮。单独检查这一步，避免点击未生效时报成首页课表超时。
    gone(login)

    find(By.text(Pattern.compile("今天和明天都没课咯～|样例课程 [0-9]{2}")))
    Unit
  }

  /** 每组各自处理 16 KB 兼容提示。首次点击可能被启动动画吞掉，直到真正出现应用界面才继续。 */
  private fun awaitFirstLaunch() {
    var warned = false
    // CI 使用简体中文，本地模拟器也可能使用英文。核对系统标题和 16 KB 正文后才操作确认按钮。
    val title = By.pkg("android").res("android:id/alertTitle")
      .text(Pattern.compile("Android 应用兼容性|Android App Compatibility"))
    val message = By.pkg("android").res("android:id/message").textContains("16 KB")
    val dismiss = By.pkg("android").res("android:id/button1")
      .text(Pattern.compile("不再显示|Don't Show Again"))
    check(device.wait(Condition<UiDevice, Boolean> {
      if (device.hasObject(title)) {
        val detail = device.findObject(message) ?: return@Condition false
        if (!warned) {
          // System.out 默认只进 logcat，使用 Runner 状态把系统列出的库写入 CI 日志。
          instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "\n::warning::Android 将以 16 KB 兼容模式运行，具体库见下方日志。\n${detail.text}\n")
          })
          warned = true
        }
        device.findObject(dismiss)?.click()
        false
      } else {
        device.hasObject(By.pkg(instrumentation.targetContext.packageName).text(Pattern.compile(".+")))
      }
    }, 60_000L)) { "未进入应用首次启动界面" }
  }

}
