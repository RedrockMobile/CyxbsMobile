package com.cyxbs.pages.map.util

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.cyxbs.pages.map.model.bean.PlaceBuildingItem
import com.cyxbs.pages.map.model.bean.PlaceItem

/**
 * @Desc : 对于一些Map数据计算的工具类
 * @Author : zzx
 * @Date : 2025/11/13 20:00
 */

/**
 * 用于计算当前坐标在地图中的真实坐标
 * @param center 容器中心的坐标
 * @param offset 当前的偏移量
 * @param currentOffset 目前点击的实际坐标
 * @param scale 放缩倍数
 * @return 返回在地图中的真实坐标
 */
fun calculateOriginPosition(
  center: Offset,
  offset: Offset,
  currentOffset: Offset,
  scale: Float
) : Offset {
  return Offset(
    x = center.x + (currentOffset.x - offset.x - center.x) / scale,
    y = center.y + (currentOffset.y - offset.y - center.y) / scale
  )
}

fun calculateRatio(
  containerSize: Size
) : Float = containerSize.width.run {
  div(containerSize.height)
}

// 计算地图的坐标换算成盒子容器的坐标
fun calculatePlaceInMap(
  mapPosition: Offset,
  containerSize: IntSize,
  mapSize: IntSize
) : Offset {
  return Offset(
    x = mapPosition.x / mapSize.width * containerSize.width,
    y = mapPosition.y / mapSize.height * containerSize.height
  )
}

// 计算是否点击的是该place的Tag，如果在范围内返回中心坐标，否则返回Offset.ZERO
fun calculateClickTagInMap(
  currentOffset: Offset,
  placeItem: PlaceItem,
  containerSize: IntSize,
  mapSize: IntSize
) : Offset {
  val currentX = currentOffset.x
  val currentY = currentOffset.y
  val tagTopLeft = calculatePlaceInMap(
    Offset(placeItem.tagLeft.toFloat(), placeItem.tagTop.toFloat()),
    containerSize,
    mapSize
  )
  val tagBottomRight = calculatePlaceInMap(
    Offset(placeItem.tagRight.toFloat(), placeItem.tagBottom.toFloat()),
    containerSize,
    mapSize
  )
  return if ((currentX > tagTopLeft.x && currentX < tagBottomRight.x && currentY > tagTopLeft.y && currentY < tagBottomRight.y)) {
    calculatePlaceInMap(
      Offset(placeItem.placeCenterX.toFloat(), placeItem.placeCenterY.toFloat()),
      containerSize,
      mapSize
    )
  } else {
    Offset.Zero
  }
}

// 计算是否点击建筑
fun calculateClickBuildingInMap(
  currentOffset: Offset,
  placeItem: PlaceItem,
  placeBuildingItem: PlaceBuildingItem,
  containerSize: IntSize,
  mapSize: IntSize
) : Offset {
  val currentX = currentOffset.x
  val currentY = currentOffset.y
  val buildingTopLeft = calculatePlaceInMap(
    Offset(placeBuildingItem.buildingLeft.toFloat(), placeBuildingItem.buildingTop.toFloat()),
    containerSize,
    mapSize
  )
  val buildingBottomRight = calculatePlaceInMap(
    Offset(placeBuildingItem.buildingRight.toFloat(), placeBuildingItem.buildingBottom.toFloat()),
    containerSize,
    mapSize
  )
  return if ((currentX > buildingTopLeft.x && currentX < buildingBottomRight.x && currentY > buildingTopLeft.y && currentY < buildingBottomRight.y)) {
    calculatePlaceInMap(
      Offset(placeItem.placeCenterX.toFloat(), placeItem.placeCenterY.toFloat()),
      containerSize,
      mapSize
    )
  } else {
    Offset.Zero
  }
}
