package com.cyxbs.pages.map.model

import com.cyxbs.components.utils.network.HttpClientNoToken
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.ktor.client.statement.readRawBytes
import io.ktor.http.contentLength
import io.ktor.http.isSuccess

internal actual fun createPlatformMapImageStore(): MapImageStore = MemoryMapImageStore()

/**
 * Web 端（JS / WasmJs）无本地文件系统，下载后校验图片头并返回 [SubsamplingImageSource.Bytes]。
 */
internal class MemoryMapImageStore : MapImageStore {
  override suspend fun readCached(): CachedMapImage? = null

  override suspend fun downloadAndCache(
    url: String,
    version: Long,
    onProgress: (Float) -> Unit,
  ): SubsamplingImageSource {
    val normalizedUrl = normalizeMapImageUrl(url)
    val bytes = HttpClientNoToken.prepareMapImageStatement(normalizedUrl, onProgress).execute { response ->
      check(response.status.isSuccess()) {
        "Map image download failed with HTTP ${response.status.value}: ${response.status.description}"
      }
      val expectedLength = response.contentLength()
      val rawBytes = response.readRawBytes()
      check(rawBytes.isNotEmpty()) { "Map image is empty" }
      if (expectedLength != null && expectedLength > 0L && rawBytes.size.toLong() != expectedLength) {
        error("Incomplete map image download: expected=$expectedLength, actual=${rawBytes.size}")
      }
      check(isSupportedImageHeader(rawBytes)) {
        "Downloaded map content is not a supported image format"
      }
      rawBytes
    }
    return SubsamplingImageSource.Bytes(
      bytes = bytes,
      key = mapImageSourceKey(version, normalizedUrl),
    )
  }

  override suspend fun invalidate() = Unit
}
