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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 直接使用 Darwin 引擎的异常类型，核对 iOS 的连接故障分类。 */
@OptIn(ExperimentalForeignApi::class)
class BackupFailureIosTest {
  /** 模拟主站无法解析和切换后断连，验证 iOS 后续请求仍沿用备用站的路径和端口。 */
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
      if (sends.size == 3) {
        throw DarwinHttpRequestException(NSError(NSURLErrorDomain, NSURLErrorCannotConnectToHost, null))
      }
      jsonResponse("{}")
    }) { install(createBackupPlugin(state) { primary }) }
    try {
      client.get(primary + path)
      assertFailsWith<DarwinHttpRequestException> { client.get(primary + path) }
      assertEquals(backup + path, state.nativeBackupUrl(primary + path))
      client.get(primary + path)
      assertEquals(listOf(primary + path, backup + path, backup + path, backup + path), sends)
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
