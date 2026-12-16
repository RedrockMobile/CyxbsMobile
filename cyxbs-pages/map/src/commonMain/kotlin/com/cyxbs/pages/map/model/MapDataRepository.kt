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

  private var cachedMapInfo: MapInfo? = null
  private var cachedButtonInfo: ButtonInfo? = null
  private var cachedCollectList: List<String>? = null
  private var cachedSearchHistory: List<PlaceItem>? = null
  private val cachedPlaceDetails = mutableMapOf<String, PlaceDetails>()

  private val _mapInfoFlow = MutableStateFlow<MapInfo?>(null)
  val mapInfoFlow: StateFlow<MapInfo?> = _mapInfoFlow

  suspend fun saveMapInfo(mapInfo: MapInfo): Boolean {
    cachedMapInfo = mapInfo
    _mapInfoFlow.value = mapInfo
    return jsonSettings.put(SETTING_KEY_MAP_INFO, mapInfo)
  }

  suspend fun getMapInfo(): MapInfo? {
    cachedMapInfo?.let { return it }
    return jsonSettings.getOrNull<MapInfo>(SETTING_KEY_MAP_INFO)?.also {
      cachedMapInfo = it
      _mapInfoFlow.value = it
    }
  }

  fun publishMapInfo(mapInfo: MapInfo) {
    cachedMapInfo = mapInfo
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
   * 保存收藏信息
   */
  fun saveCollectList(list: List<String>) {
    val snapshot = list.toList()
    if (cachedCollectList == snapshot) return
    cachedCollectList = snapshot
    mapSettings.putString(SETTING_KEY_MAP_COLLECT_LIST, defaultJson.encodeToString<List<String>>(snapshot))
  }

  /**
   * 拿取收藏信息
   */
  fun getCollectList(): List<String>? {
    cachedCollectList?.let { return it }
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_COLLECT_LIST)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<List<String>>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_COLLECT_LIST)
      }.getOrNull()
    }?.also { cachedCollectList = it }
  }

  /**
   * 保存搜索记录
   */
  fun saveSearchHistory(list: List<PlaceItem>) {
    val snapshot = list.toList()
    cachedSearchHistory = snapshot
    mapSettings.putString(SETTING_KEY_MAP_SEARCH_HISTORY, defaultJson.encodeToString<List<PlaceItem>>(snapshot))
  }

  /**
   * 拿取搜索记录
   */
  fun getSearchHistory(): List<PlaceItem>? {
    cachedSearchHistory?.let { return it }
    return mapSettings.getStringOrNull(SETTING_KEY_MAP_SEARCH_HISTORY)?.let { json ->
      runCatching {
        defaultJson.decodeFromString<List<PlaceItem>>(json)
      }.onFailure {
        mapSettings.remove(SETTING_KEY_MAP_SEARCH_HISTORY)
      }.getOrNull()
    }?.also { cachedSearchHistory = it }
  }

}
