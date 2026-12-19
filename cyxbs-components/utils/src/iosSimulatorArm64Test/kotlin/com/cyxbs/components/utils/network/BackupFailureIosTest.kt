package com.cyxbs.components.utils.network

import com.cyxbs.components.utils.network.plugin.RecordingHttpClientEngine
import com.cyxbs.components.utils.network.plugin.BackupState
import com.cyxbs.components.utils.network.plugin.createBackupPlugin
import com.cyxbs.components.utils.network.plugin.jsonResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.request.get
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorTimedOut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 直接使用 Darwin 引擎的异常类型，核对 iOS 的连接故障分类。 */
@OptIn(ExperimentalForeignApi::class)
class BackupFailureIosTest {
  /** 在 iOS 上模拟主站无法解析，核对重试和后续请求都保留路径前缀及端口。 */
  @Test
  fun dnsFailureSwitchesCourseRequests() = runBlocking {
    val sends = mutableListOf<String>()
    val primary = END_POINT_REDROCK_PROD
    val path = "/magipoke-jwzx/kebiao?week=3"
    val backup = "https://192.0.2.10:8443/api"
    val state = BackupState(this) { backup }
    val client = HttpClient(RecordingHttpClientEngine { request ->
      sends += request.url.toString()
      if (sends.size == 1) {
        throw DarwinHttpRequestException(NSError(NSURLErrorDomain, NSURLErrorCannotFindHost, null))
      }
      jsonResponse("{}")
    }) { install(createBackupPlugin(state) { primary }) }
    try {
      repeat(2) { client.get(primary + path) }
      assertEquals(backup + path, state.nativeBackupUrl(primary + path))
      assertEquals(listOf(primary + path, backup + path, backup + path), sends)
    } finally { client.close() }
  }

  /** 接受 URL 错误域内的解析及连接建立错误，断网、通用超时和其他错误域不切换。 */
  @Test
  fun onlyUrlConnectionFailuresTriggerBackup() {
    for (code in listOf(NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorCannotConnectToHost)) {
      assertTrue(DarwinHttpRequestException(NSError(NSURLErrorDomain, code, null)).shouldTryBackup())
      assertFalse(DarwinHttpRequestException(NSError("other", code, null)).shouldTryBackup())
    }
    for (code in listOf(NSURLErrorNotConnectedToInternet, NSURLErrorTimedOut)) {
      assertFalse(DarwinHttpRequestException(NSError(NSURLErrorDomain, code, null)).shouldTryBackup())
    }
  }
}
