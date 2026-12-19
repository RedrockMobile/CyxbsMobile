package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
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

  data class Failure(
    val cause: Throwable,
    val fallbackSource: SubsamplingImageSource?,
  ) : MapImageLoadResult
}

/**
 * 地图底图加载协调器。
 *
 * 通过 [MapImageStore] 统一管理缓存读取、版本/URL 比对与流式落盘：
 * - 非强制下载且本地缓存有效时优先复用本地文件数据源（避免重复下载及整图入堆）；
 * - 若 URL 变更或强制更新触发下载但失败，保留 [MapImageLoadResult.Failure.fallbackSource] 以便界面继续展示旧图。
 */
internal class MapImageLoader(
  private val store: MapImageStore = createPlatformMapImageStore(),
) {
  suspend fun load(
    request: MapImageLoadRequest,
    onDownloadStart: () -> Unit,
    onProgress: (Float) -> Unit,
  ): MapImageLoadResult {
    val normalizedUrl = normalizeMapImageUrl(request.url)
    var cached: CachedMapImage? = null
    try {
      cached = store.readCached()
      if (!request.forceDownload && cached != null && cached.url == normalizedUrl) {
        return MapImageLoadResult.Success(
          source = cached.source,
          updateAvailable = cached.version != request.version,
        )
      }

      onDownloadStart()
      val downloadedSource = store.downloadAndCache(
        url = normalizedUrl,
        version = request.version,
        onProgress = onProgress,
      )
      return MapImageLoadResult.Success(
        source = downloadedSource,
        updateAvailable = false,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      return MapImageLoadResult.Failure(
        cause = e,
        fallbackSource = cached?.source,
      )
    }
  }

  suspend fun invalidateCache() {
    store.invalidate()
  }
}
