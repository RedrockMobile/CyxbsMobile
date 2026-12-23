package com.cyxbs.pages.map.model

import com.cyxbs.pages.map.api.IMapDebugService
import com.cyxbs.pages.map.api.MapDebugInfo
import com.g985892345.provider.api.annotation.ImplProvider
import io.github.tilestream.subsampling.SubsamplingImageSource

/**
 * 地图 Debug 调试服务实现，供设置页在 Debug 包下查看地图基础信息与清除本地地图数据。
 */
@ImplProvider(clazz = IMapDebugService::class)
object MapDebugServiceImpl : IMapDebugService {

  override suspend fun getMapDebugInfo(): MapDebugInfo {
    val mapInfo = MapDataRepository.getMapInfo()
    val cached = createMapTileImageStore().readCached()
    val cachedPath = (cached?.source as? SubsamplingImageSource.File)?.path
    return MapDebugInfo(
      mapUrl = mapInfo?.mapUrl,
      pictureVersion = mapInfo?.pictureVersion,
      cachedUrl = cached?.url,
      cachedVersion = cached?.version,
      cachedFilePath = cachedPath,
      hasLocalCache = cached != null,
    )
  }

  override suspend fun clearMapData(): Boolean {
    val store = createMapTileImageStore()
    val hadCachedImage = store.readCached() != null
    val hadMapInfo = MapDataRepository.clearMapInfo()
    store.invalidate()
    return hadCachedImage || hadMapInfo
  }
}
