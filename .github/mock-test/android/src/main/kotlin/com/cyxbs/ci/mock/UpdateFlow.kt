package com.cyxbs.ci.mock

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.intent.IntentCallback
import androidx.test.runner.intent.IntentMonitorRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.UiDevice
import java.io.DataInputStream
import java.net.Inet4Address
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

/** 由正式包选择线上更新源，测试只检查用户看到的弹窗和点击后实际打开的链接。 */
internal class UpdateFlow(private val phone: Phone) {
  private val device = phone.device
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  // 官网 IPv6 不可用，关闭双栈竞速，按 IPv4 优先的解析顺序连接并保留域名校验。
  private val client = OkHttpClient.Builder()
    .fastFallback(false)
    .dns(object : Dns {
      override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).sortedBy { it !is Inet4Address }
    })
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()

  /** 通过正式应用已有的更新入口跳过版本限制，核对弹窗和真实下载目标，不安装旧版。 */
  fun verify() {
    verifyAbi()
    context.startActivity(Intent("com.mredrock.cyxbs.action.TEST_UPDATE_DIALOG")
      .setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val title = By.pkg(context.packageName).text("有新版本更新")
    check(device.wait(Until.hasObject(title), UI_TIMEOUT_MS)) { "未显示线上更新弹窗" }
    val body = phone.find(By.pkg(context.packageName).textStartsWith("最新版本: ")).text
    val suffix = "\n\n点击点击，现在就更新一发吧~"
    val version = body.substringBefore('\n').removePrefix("最新版本: ")
    val notes = body.removeSuffix(suffix).substringAfter('\n', "")
    check(version.isNotBlank() && notes.isNotBlank() && body.endsWith(suffix)) { "更新弹窗内容不完整：$body" }

    val url = clickUpdate()
    verifyBrowser(url)
    verifyApk(url)
  }

  /** 同时核对安装包中的原生库和系统选择的 ABI，防止误测模拟器专用包。 */
  private fun verifyAbi() {
    val abis = ZipFile(context.applicationInfo.sourceDir).use { apk ->
      apk.entries().asSequence().map { it.name }
        .filter { it.startsWith("lib/") && it.endsWith(".so") }
        .map { it.split('/')[1] }.toSet()
    }
    check(abis == setOf("arm64-v8a")) { "正式包应仅含 arm64-v8a，实际为 $abis" }
    val installed = device.executeShellCommand("dumpsys package " + context.packageName)
    check(Regex("""\bprimaryCpuAbi=arm64-v8a\b""").containsMatchIn(installed)) { "安装后未使用 arm64-v8a" }
  }

  /** 只在本次点击期间监听应用发出的 VIEW 请求，不拦截真实跳转，也不会读到浏览器旧标签页。 */
  private fun clickUpdate(): String {
    val monitor = IntentMonitorRegistry.getInstance()
    val targets = ArrayBlockingQueue<Uri>(1)
    val callback = IntentCallback { intent ->
      // 回调运行在应用线程，不能阻塞。只验证第一次跳转，避免降级网页掩盖错误的下载链接。
      if (intent.action == Intent.ACTION_VIEW) intent.data?.let { targets.offer(it) }
    }
    monitor.addIntentCallback(callback)
    try {
      phone.tapText("立即更新")
      val uri = checkNotNull(targets.poll(UI_TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "点击更新后应用未发起下载跳转" }
      require(uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank()) { "下载地址无效：$uri" }
      return uri.toString()
    } finally {
      monitor.removeIntentCallback(callback)
    }
  }

  /** 校验系统为实际链接选择的浏览器已到前台，跳过 Chrome 首次引导和启动中转页。 */
  private fun verifyBrowser(url: String) {
    // 正式包的可见性限制了 resolveActivity。用系统命令核对链接的实际处理应用，避免把其他页面当成浏览器。
    val encodedUrl = Uri.encode(url, ":/?#[]@!$&'()*+,;=%")
    val resolved = device.executeShellCommand(
      "cmd package resolve-activity --brief -a android.intent.action.VIEW -d $encodedUrl"
    )
    val browser = resolved.trim().substringAfterLast('\n').substringBefore('/', "")
    check(browser.isNotEmpty() && browser != "android" && browser != context.packageName) {
      "未找到默认浏览器：$resolved"
    }
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val dismissIds = listOf("signin_fre_dismiss_button", "terms_accept", "negative_button")
    var previousButton: Pair<String, Rect>? = null
    val resumed = Regex("""(?:topResumedActivity=|mResumedActivity:\s*|ResumedActivity:\s*)ActivityRecord\{\S+ u\d+ (\S+)""")
    var component = ""
    check(device.wait(Condition<UiDevice, Boolean> {
      val dump = device.executeShellCommand("dumpsys activity activities")
      component = resumed.find(dump)?.groupValues?.get(1).orEmpty()
      val previous = previousButton
      previousButton = null
      if (!component.startsWith("$browser/")) return@Condition false
      if (browser == "com.android.chrome" && component.contains("firstrun", ignoreCase = true)) {
        // 引导页动画可能吞掉首次点击。连续两次看到同一按钮停稳才点击，仍未退出时重新确认。
        val root = automation.rootInActiveWindow ?: return@Condition false
        val button = dismissIds.firstNotNullOfOrNull { id ->
          root.findAccessibilityNodeInfosByViewId("$browser:id/$id")
            .firstOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable }
        } ?: return@Condition false
        val bounds = Rect().also(button::getBoundsInScreen)
        if (bounds.isEmpty) return@Condition false
        val current = button.viewIdResourceName to bounds
        if (current == previous) {
          // 只操作当前 Chrome 节点，页面切换时不向下一页的同一坐标发送触摸。
          button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } else {
          previousButton = current
        }
        return@Condition false
      }
      !component.contains("IntentDispatcher")
    }, UI_TIMEOUT_MS)) { "点击更新后未进入浏览器，前台为 $component" }
  }

  /** 浏览器也可能打开错误页。只读取实际链接的 ZIP 文件头，不保存或安装线上 APK。 */
  private fun verifyApk(url: String) {
    val request = Request.Builder().url(url).header("Range", "bytes=0-3").build()
    client.newCall(request).execute().use { response ->
      check(response.isSuccessful) { "下载地址返回 HTTP ${response.code}" }
      check(DataInputStream(response.body.byteStream()).readInt() == 0x504b0304) { "下载地址未返回 APK/ZIP 文件头" }
    }
  }
}
