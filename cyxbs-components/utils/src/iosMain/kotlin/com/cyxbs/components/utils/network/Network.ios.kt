package com.cyxbs.components.utils.network

import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorDomain

/**
 *
 *
 * @author 985892345
 * @date 2025/1/5
 */
internal actual fun createHttpClientEngine(): HttpClientEngine = Darwin.create {

}

internal actual fun HttpClientConfig<*>.platformConfigHttpClient() {
}

/** Darwin 将通用超时映射为读写超时，无法确定请求是否已发出，只接受明确的 DNS 和连接失败。 */
internal actual fun Throwable.isPlatformConnectionFailure(): Boolean {
  val error = (this as? DarwinHttpRequestException)?.origin ?: return false
  if (error.domain != NSURLErrorDomain) return false
  return when (error.code) {
    NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorCannotConnectToHost -> true
    else -> false
  }
}
