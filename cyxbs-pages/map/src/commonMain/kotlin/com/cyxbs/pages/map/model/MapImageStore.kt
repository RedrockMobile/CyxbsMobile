package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.onDownload
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpStatement
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess

internal data class CachedMapImage(
  val source: SubsamplingImageSource,
  val version: Long,
  val url: String,
)

/**
 * 地图底图跨平台缓存与下载存储契约。
 *
 * 非 Web 端通过文件系统流式落盘并返回 [SubsamplingImageSource.File]，避免整图进堆内存；
 * Web 端无本地文件系统，直接返回 [SubsamplingImageSource.Bytes]。
 */
internal interface MapImageStore {
  /** 读取当前有效缓存；若文件缺失、大小不匹配或头部校验失败则返回 null */
  suspend fun readCached(): CachedMapImage?

  /**
   * 下载并保存指定版本的地图底图。
   * 仅当下载、校验与原子提交全部成功后才替换当前缓存；失败或取消不得破坏已有旧缓存。
   */
  suspend fun downloadAndCache(
    url: String,
    version: Long,
    onProgress: (Float) -> Unit,
  ): SubsamplingImageSource

  /** 主动清理本地缓存（如底层解码器报错文件损坏时触发自愈） */
  suspend fun invalidate()
}

internal expect fun createPlatformMapImageStore(): MapImageStore

/**
 * 后端返回的为 http 开头，苹果 ATS 不允许明文 http，统一转为 https。
 */
internal fun normalizeMapImageUrl(url: String): String {
  return if (url.startsWith("http://")) {
    url.replaceFirst("http://", "https://")
  } else {
    url
  }
}

internal fun mapImageSourceKey(version: Long, normalizedUrl: String): String =
  "$version|$normalizedUrl"

/**
 * 校验文件前导魔数是否为支持的图片格式（JPEG / PNG / WebP），
 * 防止 CDN 返回 HTML 错误页或被截断的数据写入本地缓存。
 */
internal fun isSupportedImageHeader(header: ByteArray, length: Int = header.size): Boolean {
  if (length < 3) return false
  // JPEG: FF D8 FF
  if (
    header[0] == 0xFF.toByte() &&
    header[1] == 0xD8.toByte() &&
    header[2] == 0xFF.toByte()
  ) {
    return true
  }
  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (
    length >= 8 &&
    header[0] == 0x89.toByte() &&
    header[1] == 0x50.toByte() &&
    header[2] == 0x4E.toByte() &&
    header[3] == 0x47.toByte() &&
    header[4] == 0x0D.toByte() &&
    header[5] == 0x0A.toByte() &&
    header[6] == 0x1A.toByte() &&
    header[7] == 0x0A.toByte()
  ) {
    return true
  }
  // WebP: "RIFF" + 4 bytes + "WEBP"
  if (
    length >= 12 &&
    header[0] == 'R'.code.toByte() &&
    header[1] == 'I'.code.toByte() &&
    header[2] == 'F'.code.toByte() &&
    header[3] == 'F'.code.toByte() &&
    header[8] == 'W'.code.toByte() &&
    header[9] == 'E'.code.toByte() &&
    header[10] == 'B'.code.toByte() &&
    header[11] == 'P'.code.toByte()
  ) {
    return true
  }
  return false
}

internal fun ensureSuccessfulImageResponse(status: HttpStatusCode) {
  check(status.isSuccess()) {
    "Map image download failed with HTTP ${status.value}: ${status.description}"
  }
}

internal fun validateDownloadedMapImage(
  writtenBytes: Long,
  contentLength: Long?,
  headerBytes: ByteArray,
  headerLength: Int = headerBytes.size,
) {
  check(writtenBytes > 0L) { "Map image is empty" }
  if (contentLength != null && contentLength > 0L && writtenBytes != contentLength) {
    error("Incomplete map image download: expected=$contentLength, actual=$writtenBytes")
  }
  check(isSupportedImageHeader(headerBytes, headerLength)) {
    "Downloaded map content is not a supported image format"
  }
}

private const val PROGRESS_EMIT_STEP = 0.01f

internal suspend fun HttpClient.prepareMapImageStatement(
  normalizedUrl: String,
  onProgress: (Float) -> Unit,
): HttpStatement {
  var lastEmittedProgress = -1f
  return prepareGet(normalizedUrl) {
    // 地图底图体积较大，局部放宽全局 10s requestTimeout，避免弱网下载必然超时
    timeout {
      requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
      socketTimeoutMillis = 30_000L
    }
    onDownload { bytesSentTotal, contentLength ->
      val progress = if (contentLength != null && contentLength > 0L) {
        (bytesSentTotal.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
      } else {
        0f
      }
      if (lastEmittedProgress < 0f || progress >= 1f || progress - lastEmittedProgress >= PROGRESS_EMIT_STEP) {
        lastEmittedProgress = progress
        onProgress(progress)
      }
    }
  }
}
