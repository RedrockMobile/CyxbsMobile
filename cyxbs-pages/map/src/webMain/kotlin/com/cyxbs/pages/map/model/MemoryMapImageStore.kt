package com.cyxbs.pages.map.model

import com.cyxbs.components.utils.network.HttpClientNoToken
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.ktor.client.statement.readRawBytes
import io.ktor.http.contentLength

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
      ensureSuccessfulImageResponse(response.status)
      val expectedLength = response.contentLength()
      val rawBytes = response.readRawBytes()
      validateDownloadedMapImage(
        writtenBytes = rawBytes.size.toLong(),
        contentLength = expectedLength,
        headerBytes = rawBytes,
      )
      rawBytes
    }
    return SubsamplingImageSource.Bytes(
      bytes = bytes,
      key = mapImageSourceKey(version, normalizedUrl),
    )
  }

  override suspend fun invalidate() = Unit
}
