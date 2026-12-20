package com.cyxbs.ci.mock

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.UiDevice
import java.io.DataInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile
import org.json.JSONObject

/** 在已清数据的模拟器上验证官网更新，独立获取预期值，不向应用注入更新数据。 */
internal class UpdateFlow(private val phone: Phone) {
  private val device = phone.device
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  /** 通过正式应用已有的更新入口跳过版本限制，核对弹窗和真实下载目标，不安装旧版。 */
  fun verify() {
    verifyAbi()
    val info = readUrl("https://app.redrock.team/cyxbsAppUpdate.json") {
      JSONObject(it.bufferedReader().readText())
    }
    val version = info.requiredText("version_name")
    val notes = info.requiredText("update_content")
    val url = info.requiredText("apk_url")
    val uri = Uri.parse(url)
    require(uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank()) { "官网 APK 地址无效：$url" }

    context.startActivity(Intent("com.mredrock.cyxbs.action.TEST_UPDATE_DIALOG")
      .setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val title = By.pkg(context.packageName).text("有新版本更新")
    check(device.wait(Until.hasObject(title), UI_TIMEOUT_MS)) { "未显示线上更新弹窗" }
    val body = phone.find(By.pkg(context.packageName).textStartsWith("最新版本: ")).text
    // 逐字核对实际文案，不能忽略空格、换行或版本后的固定提示。
    val expected = "最新版本: $version\n$notes\n\n点击点击，现在就更新一发吧~"
    check(body == expected) { "更新弹窗与官网不符，期望 $expected，实际 $body" }

    // 正式应用的包可见性会限制 resolveActivity。用 UI Automator 查询系统解析结果，无需改正式包清单。
    val resolved = device.executeShellCommand(
      "cmd package resolve-activity --brief -a android.intent.action.VIEW -d ${encodeUrl(url)}"
    )
    val browser = resolved.trim().substringAfterLast('\n').substringBefore('/', "")
    check(browser.isNotEmpty() && browser != "android" && browser != context.packageName) {
      "未找到默认浏览器：$resolved"
    }
    clickUpdate(title)
    verifyBrowser(browser, url)

    // 浏览器跳转成功也可能只拿到错误页。仅请求 ZIP 文件头，不保存或安装线上 APK。
    readUrl(encodeUrl(url), "bytes=0-3") {
      check(DataInputStream(it).readInt() == 0x504b0304) { "下载地址未返回 APK/ZIP 文件头" }
    }
  }

  /** 等更新按钮停稳再点击。只有原弹窗持续处于前台时才重试，最多额外点击三次。 */
  private fun clickUpdate(title: BySelector) {
    val selector = By.pkg(context.packageName).text("立即更新")
    var lastBounds: android.graphics.Rect? = null
    for (attempt in 1..4) {
      // 跳转可能恰好发生在两次点击之间。重新定位，不在浏览器启动时等待旧按钮重新出现。
      val buttons = device.findObjects(selector)
      if (attempt > 1 && (buttons.isEmpty() || device.currentPackageName != context.packageName)) return
      val target = checkNotNull(buttons.singleOrNull()) { "更新弹窗必须有且仅有一个立即更新按钮" }
      val button = if (target.visibleBounds == lastBounds) target else phone.settledObject(selector)
      val bounds = button.visibleBounds
      check(button.isEnabled && !bounds.isEmpty) { "立即更新按钮不可用" }
      lastBounds = bounds
      println("第 ${attempt} 次点击立即更新，位置 $bounds")
      button.click()

      // 浏览器可能先显示启动页或首次使用引导，离开弹窗后只由 verifyBrowser 检查跳转结果。
      if (attempt == 4) return
      val leftDialog = device.wait(Condition<UiDevice, Boolean> {
        it.currentPackageName != context.packageName || !it.hasObject(title)
      }, 5_000L)
      if (leftDialog) return
    }
  }

  /** JSONObject.getString 会把非字符串也转成文本，这里要求官网返回非空字符串。 */
  private fun JSONObject.requiredText(key: String): String {
    val value = opt(key)
    require(value is String && value.isNotBlank()) { "官网更新信息缺少有效的 $key" }
    return value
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

  /** 等到浏览器真正打开下载地址。首次运行只跳过 Chrome 引导，启动中转页不能算成功。 */
  private fun verifyBrowser(browser: String, url: String) {
    val skipped = mutableSetOf<String>()
    var component = ""
    var actual: String? = null
    check(device.wait(Condition<UiDevice, Boolean> {
      val foreground = foregroundView()
      component = foreground.first
      actual = foreground.second
      if (!component.startsWith("$browser/")) return@Condition false
      if (browser == "com.android.chrome" && component.contains("firstrun", ignoreCase = true)) {
        for (id in listOf("signin_fre_dismiss_button", "terms_accept", "negative_button")) {
          if (id in skipped) continue
          val button = device.findObject(By.res(browser, id)) ?: continue
          button.click()
          skipped.add(id)
          break
        }
        return@Condition false
      }
      val target = actual ?: return@Condition false
      if (component.contains("IntentDispatcher")) return@Condition false
      check(encodeUrl(target) == encodeUrl(url)) { "浏览器地址与官网不符，期望 $url，实际 $target" }
      true
    }, UI_TIMEOUT_MS)) { "点击更新后未进入下载页，前台为 $component，地址为 $actual" }
  }

  /** 用前台 Activity 的记录 ID 找到它的 VIEW Intent，排除后台历史任务里相同的下载地址。 */
  private fun foregroundView(): Pair<String, String?> {
    val dump = device.executeShellCommand("dumpsys activity activities")
    val resumed = Regex("""(?:topResumedActivity=|mResumedActivity:\s*|ResumedActivity:\s*)ActivityRecord\{(\S+) u\d+ (\S+) """)
      .find(dump) ?: return "" to null
    val (id, component) = resumed.destructured
    val record = dump.split(Regex("""\n\s*\* Hist\s+#\d+:\s*"""))
      .firstOrNull { it.startsWith("ActivityRecord{$id ") } ?: return component to null
    val intent = Regex("""\n\s*Intent \{([^\n]+)\}""").find(record)?.groupValues?.get(1)
    if (intent == null || "act=android.intent.action.VIEW " !in intent) return component to null
    return component to Regex("""\bdat=(\S+)""").find(intent)?.groupValues?.get(1)
  }

  /** 保留路径、查询参数和已有转义，兼容地址里的中文文件名。 */
  private fun encodeUrl(url: String) = Uri.encode(url, ":/?#[]@!$&'()*+,;=%")

  /** 在测试线程读取官网响应，按需限制请求范围，读取结束后关闭连接。 */
  private fun <T> readUrl(url: String, range: String? = null, read: (InputStream) -> T): T {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 30_000
    connection.readTimeout = 30_000
    if (range != null) connection.setRequestProperty("Range", range)
    return try {
      connection.inputStream.use(read)
    } finally {
      connection.disconnect()
    }
  }
}
