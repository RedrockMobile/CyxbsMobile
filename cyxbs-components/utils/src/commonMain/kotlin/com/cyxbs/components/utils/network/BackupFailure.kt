package com.cyxbs.components.utils.network

import io.ktor.client.network.sockets.ConnectTimeoutException

/**
 * 仅在解析域名或建立连接失败时尝试备用地址。读写及请求总超时时，服务端可能已经处理了请求，
 * 不能自动重发。只检查引擎直接抛出的异常，避免误判认证失败和协程取消。
 */
internal fun Throwable.shouldTryBackup(): Boolean =
  this is ConnectTimeoutException || isPlatformConnectionFailure()

/** 识别平台能明确区分的 DNS 和连接建立错误。 */
internal expect fun Throwable.isPlatformConnectionFailure(): Boolean
