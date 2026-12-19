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
  private val proxy = "https://gh-proxy.com/"
  private val releases = "https://github.com/RedrockMobile/CyxbsMobile/releases"
  private val json = "$releases/latest/download/cyxbsAppUpdate.json"
  private val api = "https://api.github.com/repos/RedrockMobile/CyxbsMobile/releases/latest"
  private val website = "https://app.redrock.team/cyxbsAppUpdate.json"
  private val sources = listOf(website, proxy + json, proxy + api, json, api)
  private val apk = "$releases/download/v7.0.1-95/CyxbsMobile-v7.0.1-95.Apk"
  private val cdn = "https://cdn.redrock.team/app/掌上重邮.apk"
  private val manifest = """{"version_name":"7.0.1","version_code":95,"apk_url":"$apk","update_content":"更新"}"""
  private val release = """
    {"tag_name":"v7.0.1-95","body":"更新","assets":[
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
          proxy + json, json -> manifest
          else -> release
        }
      }
      assertEquals(sources.take(index + 1), calls)
      assertEquals(listOf(cdn, proxy + apk, proxy + apk, apk, apk)[index], info.apkUrl)
      assertEquals(95L, info.versionCode)
      assertEquals("7.0.1", info.versionName)
      assertEquals("更新", info.updateContent)
    }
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

  /** ZIP 不能直接安装。遇到压缩包就换源，同一 Release 有多个附件时跳过 ZIP。 */
  @Test
  fun skipsZipArchives() = runTest {
    val zip = "$apk.zip"
    val info = chain.request { url ->
      when (url) {
        website -> manifest.replace(apk, "$cdn.ZIP?download=1")
        json, proxy + json -> manifest.replace(apk, zip)
        proxy + api -> release.replace(apk, zip)
        else -> release.replace("cyxbsAppUpdate.json", "app.Apk.zip")
      }
    }
    assertEquals(apk, info.apkUrl)
  }

  /** 空响应、代理篡改的站外地址或错误版本、网关 HTML 都不能阻止后续查询。 */
  @Test
  fun skipsInvalidResponses() = runTest {
    val replies = listOf(
      "{}",
      manifest.replace(apk, "https://other.example/file.apk"),
      release.replace(apk, "$releases/download/v7.0.0-94/app.Apk"),
      "<html>502</html>",
      release,
    ).iterator()
    val info = chain.request { replies.next() }
    assertEquals(apk, info.apkUrl)
    assertEquals(false, replies.hasNext())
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
