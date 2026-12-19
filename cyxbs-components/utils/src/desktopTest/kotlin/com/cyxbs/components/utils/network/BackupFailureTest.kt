package com.cyxbs.components.utils.network

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 Ktor 仅允许明确的 DNS 和建立连接失败触发容灾。 */
class BackupFailureTest {
  /** 即使认证异常内部是 DNS 失败，也不能重发原业务请求。 */
  @Test
  fun onlyConnectionEstablishmentFailuresTriggerBackup() {
    listOf(
      UnknownHostException("DNS 失败"), ConnectTimeoutException("连接超时"),
      ConnectException("连接拒绝"), NoRouteToHostException("路由不可达"),
    ).forEach { assertTrue(it.shouldTryBackup(), it.toString()) }
    listOf(
      SocketTimeoutException("读写超时"), HttpRequestTimeoutException("https://example.test", 10_000),
      IOException("普通 IO"), SocketException("连接重置"), SSLHandshakeException("证书错误"),
      CancellationException("取消"), IllegalStateException("业务失败"),
      IOException("认证获取失败", UnknownHostException("刷新域名 DNS 失败")),
    ).forEach { assertFalse(it.shouldTryBackup(), it.toString()) }
  }
}
