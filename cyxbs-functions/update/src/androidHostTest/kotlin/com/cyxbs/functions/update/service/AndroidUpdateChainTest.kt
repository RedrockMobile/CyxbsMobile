package com.cyxbs.functions.update.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 用预设响应验证 Android 更新源的顺序、失败边界和浏览器最终收到的下载地址。 */
class AndroidUpdateChainTest {
  private val chain = AppUpdatePlatform.updateChain
  private val proxies = listOf(
    "https://gh-proxy.com/",
    "https://gh.geekertao.top/",
    "https://gh-proxy.org/",
    "https://ghfile.geekertao.top/",
  )
  private val releases = "https://github.com/RedrockMobile/CyxbsMobile/releases"
  private val json = "$releases/latest/download/cyxbsAppUpdate.json"
  private val api = "https://api.github.com/repos/RedrockMobile/CyxbsMobile/releases/latest"
  private val history = api.removeSuffix("/latest") + "?per_page=30&page="
  private val website = "https://app.redrock.team/cyxbsAppUpdate.json"
  private val proxyJson = proxies.map { it + json }
  private val proxyApi = proxies.map { it + api }
  private val sources = listOf(website) + proxyJson + proxyApi + listOf(json, api)
  private val apk = "$releases/download/v7.0.1-95/CyxbsMobile-v7.0.1-95.Apk"
  private val cdn = "https://cdn.redrock.team/app/掌上重邮.apk"
  private val manifest = """{"version_name":"7.0.1","version_code":95,"apk_url":"$apk","update_content":"更新"}"""
  private val notes = """## Android\n\n更新\n\n## iOS\n\n苹果更新"""
  private val release = """
    {"tag_name":"v7.0.1-95","body":"$notes","assets":[
      {"browser_download_url":"$releases/download/v7.0.1-95/cyxbsAppUpdate.json"},
      {"browser_download_url":"$apk"}
    ]}
  """

  /** 逐个模拟首个成功的更新源，确认命中后没有额外请求，且仅代理线路改写下载地址。 */
  @Test
  fun stopsAtFirstValidSource() = runTest {
    for ((index, success) in sources.withIndex()) {
      val calls = mutableListOf<String>()
      val info = chain.request { url ->
        calls += url
        if (url != success) throw IOException("线路不可用")
        when (url) {
          website -> manifest.replace(apk, cdn)
          in proxyJson, json -> manifest
          else -> release
        }
      }
      assertEquals(sources.take(index + 1), calls)
      val prefix = proxies.firstOrNull { success.startsWith(it) }.orEmpty()
      assertEquals(if (success == website) cdn else prefix + apk, info.apkUrl)
      assertEquals(95L, info.versionCode)
      assertEquals("7.0.1", info.versionName)
      assertEquals("更新", info.updateContent)
    }
  }

  /** 仅 Android 的下载路径保留平台后缀，版本比较只使用数字。iOS 标签即使附有 APK 也应跳过。 */
  @Test
  fun acceptsAndroidOnlyReleaseTag() = runTest {
    val info = chain.request { url ->
      when (url) {
        in proxyApi -> release.replace("v7.0.1-95", "v7.0.1-95-ios")
        api -> release.replace("v7.0.1-95", "v7.0.1-95-android")
          .replace(notes, """## Android\r\n\r\n第一行\r\n\r\n📅 第二行""")
        else -> throw IOException("清单不可用")
      }
    }
    assertEquals("7.0.1", info.versionName)
    assertEquals(95L, info.versionCode)
    assertEquals(apk.replace("v7.0.1-95", "v7.0.1-95-android"), info.apkUrl)
    assertEquals("第一行\n\n📅 第二行", info.updateContent)
  }

  /** 无分段、空段和只含 iOS 文案的记录不能作为更新内容，继续从历史记录读取 Android 段。 */
  @Test
  fun skipsMissingAndroidNotes() = runTest {
    val proxy = proxies.first()
    val valid = release.replace(notes, """## iOS\n苹果更新\n## Android\n安卓更新\n## 其他\n附注""")
    val info = chain.request { url ->
      when (url) {
        proxy + api -> release.replace(notes, "旧版更新")
        proxy + history + 1 -> listOf(
          release.replace("\"$notes\"", "null"),
          release.replace(notes, """## iOS\n苹果更新"""),
          release.replace(notes, """## Android\n\n## iOS\n苹果更新"""),
          valid,
        ).joinToString(",", "[", "]")
        else -> throw IOException("清单不可用")
      }
    }
    assertEquals("安卓更新", info.updateContent)
  }

  /** iOS 占用 Latest 时沿同一代理翻页，跳过非正式版本和无 APK 的记录，找到正式包立即停止。 */
  @Test
  fun findsAndroidReleaseAfterIosLatest() = runTest {
    val proxy = proxies.first()
    val ios = """{"tag_name":"v7.1.0-97-ios","assets":[],"body":null}"""
    val firstPage = List(30) { ios }.joinToString(",", "[", "]")
    val draft = release.replaceFirst("{", """{"draft":true,""")
    val beta = release.replaceFirst("{", """{"prerelease":true,""")
    val missingApk = release.replace(apk, "$apk.zip")
    val android = release.replace("v7.0.1-95", "v7.0.2-96-android")
    val calls = mutableListOf<String>()
    val info = chain.request { url ->
      calls += url
      when (url) {
        proxy + api -> ios
        proxy + history + 1 -> firstPage
        proxy + history + 2 -> "[$draft,$beta,$missingApk,$android,$release]"
        else -> throw IOException("清单不可用")
      }
    }
    assertEquals(listOf(website) + proxyJson + listOf(proxy + api, proxy + history + 1, proxy + history + 2), calls)
    assertEquals(96L, info.versionCode)
    assertEquals("7.0.2", info.versionName)
    assertEquals("更新", info.updateContent)
    assertEquals(proxy + apk.replace("v7.0.1-95", "v7.0.2-96-android"), info.apkUrl)
  }

  /** 代理忽略页码时不重复扫描，切换线路后可从单页历史找到双端包。 */
  @Test
  fun skipsRepeatedPagesAndRecoversOnNextProxy() = runTest {
    val ios = """{"tag_name":"v7.0.2-96-ios"}"""
    val repeated = List(30) { ios }.joinToString(",", "[", "]")
    val info = chain.request { url ->
      when (url) {
        in proxyApi -> ios
        proxies[0] + history + 1, proxies[0] + history + 2 -> repeated
        proxies[1] + history + 1 -> "[$release]"
        website, in proxyJson -> throw IOException("清单不可用")
        else -> error("多余请求 $url")
      }
    }
    assertEquals(proxies[1] + apk, info.apkUrl)
  }

  /** 大小写只影响后缀识别，交给浏览器的下载路径必须与 Release 上的原始文件名一致。 */
  @Test
  fun preservesApkExtensionCase() = runTest {
    for (suffix in listOf("apk", "Apk", "APK", "aPk")) {
      val file = apk.substringBeforeLast('.') + "." + suffix
      for (source in listOf(json, api)) {
        val info = chain.request { url ->
          if (url != source) throw IOException("线路不可用")
          val response = if (url == json) manifest else release
          response.replace(apk, file)
        }
        assertEquals(file, info.apkUrl)
      }
    }
  }

  /** 只有 API 需要从多个附件里选 APK，跳过 ZIP 和 JSON。 */
  @Test
  fun selectsApkFromReleaseAssets() = runTest {
    val info = chain.request { url ->
      when (url) {
        in proxyApi -> release.replace(apk, "$apk.zip")
        api -> release.replace("cyxbsAppUpdate.json", "app.Apk.zip")
        else -> throw IOException("清单不可用")
      }
    }
    assertEquals(apk, info.apkUrl)
  }

  /** 清单中的外部地址和已带代理前缀的链接原样返回，不因协议、后缀或签名参数换源。 */
  @Test
  fun preservesManifestDownloadUrls() = runTest {
    val downloads = listOf(
      cdn,
      "http://cdn.example/app.apk",
      "https://storage.example/download?key=a%2Fb&sig=ab%2Bcd%3D",
      "https://cdn.example/app.zip",
      "https://github.com.example/app.apk",
    ) + proxies.map { it + apk }
    for (source in listOf(website, json) + proxyJson) {
      for (download in downloads) {
        val calls = mutableListOf<String>()
        val info = chain.request { url ->
          calls += url
          if (url != source) throw IOException("线路不可用")
          manifest.replace(apk, download)
        }
        assertEquals(download, info.apkUrl)
        assertEquals(sources.take(sources.indexOf(source) + 1), calls)
      }
    }
  }

  /** JSON 和 API 都可以指向其他 GitHub 仓库，下载沿用命中的代理，不限制仓库和路径。 */
  @Test
  fun onlyPrefixesGithubDownloads() = runTest {
    val download = "https://github.com/other/repo/raw/main/app.Apk?download=1"
    val asset = "https://github.com/other/repo/releases/download/stable/app.APK"
    for (proxy in proxies) {
      val fromJson = chain.request { url ->
        if (url != proxy + json) throw IOException("线路不可用")
        manifest.replace(apk, download)
      }
      assertEquals(proxy + download, fromJson.apkUrl)
      for ((original, expected) in listOf(asset to proxy + asset, cdn to cdn)) {
        val fromApi = chain.request { url ->
          if (url != proxy + api) throw IOException("线路不可用")
          release.replace(apk, original)
        }
        assertEquals(expected, fromApi.apkUrl)
      }
    }
  }

  /** 清单字段缺失、API 标签无法解析或网关返回 HTML 时继续查询。 */
  @Test
  fun skipsInvalidResponses() = runTest {
    val calls = mutableListOf<String>()
    val info = chain.request { url ->
      calls += url
      when (url) {
        website -> "{}"
        in proxyJson -> manifest.replace(apk, "")
        in proxyApi -> release.replace("v7.0.1-95", "v7.0.1")
        in proxies.map { it + history + 1 } -> "[]"
        json -> "<html>502</html>"
        else -> release
      }
    }
    assertEquals(apk, info.apkUrl)
    val apiCalls = proxies.flatMap { listOf(it + api, it + history + 1) }
    assertEquals(listOf(website) + proxyJson + apiCalls + listOf(json, api), calls)
  }

  /** 全部失败时向共享检查器传递最后一次错误。 */
  @Test
  fun reportsLastFailure() = runTest {
    val error = assertFailsWith<IOException> {
      chain.request { throw IOException(it) }
    }
    assertEquals(api, error.message)
  }

  /** 在任意一环取消都要终止整条消费链，外层 orElse 不能把取消当作普通失败。 */
  @Test
  fun cancellationStopsFallback() = runTest {
    for ((index, cancelled) in sources.withIndex()) {
      val calls = mutableListOf<String>()
      assertFailsWith<CancellationException> {
        chain.request { url ->
          calls += url
          if (url == cancelled) throw CancellationException()
          throw IOException("线路不可用")
        }
      }
      assertEquals(sources.take(index + 1), calls)
    }
  }
}
