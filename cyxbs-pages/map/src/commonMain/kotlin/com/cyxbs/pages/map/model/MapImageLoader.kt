package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import com.cyxbs.pages.map.util.MapImageDownloadResult
import com.cyxbs.pages.map.util.MapImageHelper
import com.cyxbs.pages.map.util.cachedImageSource
import kotlinx.coroutines.CancellationException

internal data class MapImageLoadRequest(
  val url: String,
  val version: Long,
  val forceDownload: Boolean,
)

internal sealed interface MapImageLoadResult {
  data class Success(
    val source: SubsamplingImageSource,
    val updateAvailable: Boolean,
  ) : MapImageLoadResult

  data class Failure(val cause: Throwable) : MapImageLoadResult
}

/**
 * 地图底图加载器。
 *
 * 优先复用本地缓存文件并把文件路径交给分片解码器，避免把整张底图读入堆内存；
 * 缓存写入失败（如 Web 端无文件系统）时退回内存字节数据源。
 */
internal class MapImageLoader(
  private val readCachedSource: suspend (Long) -> SubsamplingImageSource? = { cachedImageSource(it) },
  private val readCachedVersion: () -> Long? = { MapDataRepository.getMapVersion() },
  private val downloadImage: suspend (String, (Long, Long) -> Unit) -> MapImageDownloadResult =
    { url, listener -> MapImageHelper.downloadImage(url, listener) },
  private val saveVersion: (Long) -> Unit = { MapDataRepository.saveMapVersion(it) },
) {
  suspend fun load(
    request: MapImageLoadRequest,
    onDownloadStart: () -> Unit,
    onProgress: (Float) -> Unit,
  ): MapImageLoadResult {
    try {
      if (!request.forceDownload) {
        val cachedVersion = readCachedVersion()
        val cachedSource = cachedVersion?.let { readCachedSource(it) }
        if (cachedSource != null) {
          return MapImageLoadResult.Success(
            source = cachedSource,
            updateAvailable = cachedVersion != request.version,
          )
        }
      }

      onDownloadStart()
      val downloadResult = downloadImage(request.url) { bytesSent, contentLength ->
        val progress = if (contentLength > 0L) {
          (bytesSent.toFloat() / contentLength).coerceIn(0f, 1f)
        } else {
          0f
        }
        onProgress(progress)
      }
      if (downloadResult.isCached) {
        try {
          saveVersion(request.version)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
        }
      }
      val cachedSource = if (downloadResult.isCached) {
        readCachedSource(request.version)
      } else {
        null
      }
      return MapImageLoadResult.Success(
        source = cachedSource ?: SubsamplingImageSource.Bytes(
          bytes = downloadResult.bytes,
          key = request.version,
        ),
        updateAvailable = false,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      return MapImageLoadResult.Failure(e)
    }
  }
}
