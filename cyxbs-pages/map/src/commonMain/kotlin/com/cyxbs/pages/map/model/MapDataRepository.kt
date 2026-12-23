package com.cyxbs.pages.map.model

import com.cyxbs.components.config.json.JsonSettingsFactory
import com.cyxbs.components.config.json.getOrNull
import com.cyxbs.components.config.json.put
import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.components.config.sp.PreferencesSettings
import com.cyxbs.pages.map.model.bean.ButtonInfo
import com.cyxbs.pages.map.model.bean.MapInfo
import com.cyxbs.pages.map.model.bean.PlaceDetails
import com.cyxbs.pages.map.model.bean.PlaceItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * @Desc : 地图的本地数据存储仓库层
 * @Author : zzx
 * @Date : 2025/11/24 18:51
 */

val mapSettings = PreferencesSettings.get("MapSettings")

object MapDataRepository {

  private const val SETTING_KEY_MAP_INFO = "map_info" // 地图基本信息
  private const val SETTING_KEY_MAP_BUTTON_INFO = "map_button_info" // 地图按钮信息
  private const val SETTING_KEY_MAP_PLACE_DETAIL = "map_place_detail" // 地点详细信息
  private const val SETTING_KEY_MAP_COLLECT_LIST = "map_collect_list" // 收藏列表
  private const val SETTING_KEY_MAP_SEARCH_HISTORY = "map_search_history" // 搜索历史

  /**
   * 因为保存地图信息的这个数据过大，在desktop上会超出上限爆红
   * 故这里迁移为json存储
   */
  private val jsonSettings = JsonSettingsFactory.get("map")

  private var cachedButtonInfo: ButtonInfo? = null
  private val cachedPlaceDetails = mutableMapOf<String, PlaceDetails>()

  private val _mapInfoFlow = MutableStateFlow<MapInfo?>(null)
  val mapInfoFlow: StateFlow<MapInfo?> = _mapInfoFlow

  internal fun clearMemoryCache() {
    cachedButtonInfo = null
    cachedPlaceDetails.clear()
    _mapInfoFlow.value = null
  }

  internal suspend fun clearMapInfo(): Boolean {
    val existed = jsonSettings.getOrNull<MapInfo>(SETTING_KEY_MAP_INFO) != null
    jsonSettings.remove(SETTING_KEY_MAP_INFO)
    clearMemoryCache()
    return existed
  }

  suspend fun saveMapInfo(mapInfo: MapInfo): Boolean {
    val saved = jsonSettings.put(SETTING_KEY_MAP_INFO, mapInfo)
    if (saved) {
      _mapInfoFlow.value = mapInfo
    }
    return saved
  }

  suspend fun getMapInfo(): MapInfo? {
    return jsonSettings.getOrNull<MapInfo>(SETTING_KEY_MAP_INFO)?.also {
      _mapInfoFlow.value = it
    }
  }

  fun publishMapInfo(mapInfo: MapInfo) {
    _mapInfoFlow.value = mapInfo
  }

  /**
   * 保存按钮信息
   */
  fun saveButtonInfo(buttonInfo: ButtonInfo) {
    if (cachedButtonInfo == buttonInfo) return
    cachedButtonInfo = buttonInfo
    mapSettings.putString(SETTING_KEY_MAP_BUTTON_INFO, defaultJson.encodeToString<ButtonInfo>(buttonInfo))
  }

  /**
   * 拿取按钮信息
   */
  fun getButtonInfo(): ButtonInfo? {
    cachedButtonInfo?.let { return it }
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_BUTTON_INFO)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<ButtonInfo>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_BUTTON_INFO)
      }.getOrNull()
    }?.also { cachedButtonInfo = it }
  }

  /**
   * 保存地点详细信息
   */
  fun savePlaceDetails(placeId: String, placeDetails: PlaceDetails) {
    if (cachedPlaceDetails[placeId] == placeDetails) return
    cachedPlaceDetails[placeId] = placeDetails
    mapSettings.putString(SETTING_KEY_MAP_PLACE_DETAIL + placeId, defaultJson.encodeToString<PlaceDetails>(placeDetails))
  }

  /**
   * 拿取地点详细信息
   */
  fun getPlaceDetails(placeId: String): PlaceDetails? {
    cachedPlaceDetails[placeId]?.let { return it }
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_PLACE_DETAIL + placeId)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<PlaceDetails>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_PLACE_DETAIL + placeId)
      }.getOrNull()
    }?.also { cachedPlaceDetails[placeId] = it }
  }

  /**
   * 保存收藏信息（账号强相关，直写持久化避免切号/单测内存串态）
   */
  fun saveCollectList(list: List<String>) {
    mapSettings.putString(SETTING_KEY_MAP_COLLECT_LIST, defaultJson.encodeToString<List<String>>(list))
  }

  /**
   * 拿取收藏信息
   */
  fun getCollectList(): List<String>? {
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_COLLECT_LIST)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<List<String>>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_COLLECT_LIST)
      }.getOrNull()
    }
  }

  /**
   * 保存搜索记录
   */
  fun saveSearchHistory(list: List<PlaceItem>) {
    mapSettings.putString(SETTING_KEY_MAP_SEARCH_HISTORY, defaultJson.encodeToString<List<PlaceItem>>(list))
  }

  /**
   * 拿取搜索记录
   */
  fun getSearchHistory(): List<PlaceItem>? {
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_SEARCH_HISTORY)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<List<PlaceItem>>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_SEARCH_HISTORY)
      }.getOrNull()
    }
  }

}
