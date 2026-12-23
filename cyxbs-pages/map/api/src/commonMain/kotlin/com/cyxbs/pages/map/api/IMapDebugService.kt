package com.cyxbs.pages.map.api

/**
 * 地图基础调试信息（不包含建筑列表与地点详情）。
 */
data class MapDebugInfo(
  val mapUrl: String?,
  val pictureVersion: Long?,
  val cachedUrl: String?,
  val cachedVersion: Long?,
  val cachedFilePath: String?,
  val hasLocalCache: Boolean,
)

/**
 * 供设置页 Debug 菜单调用的地图调试服务。
 */
interface IMapDebugService {
  /** 获取地图接口版本号、图片地址与本地图片缓存状态（不含建筑详细信息）。 */
  suspend fun getMapDebugInfo(): MapDebugInfo

  /**
   * 清除本地地图图片缓存与基础信息缓存。
   *
   * @return true 表示存在地图数据并已清除；false 表示本地原本不存在地图数据。
   */
  suspend fun clearMapData(): Boolean
}
