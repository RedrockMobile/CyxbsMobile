package com.cyxbs.pages.map.widget

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.cyxbs.components.view.subsampling.gesture.SubsamplingTransformState

/**
 * @Desc : 地图组件的状态
 * @Author : zzx
 * @Date : 2025/11/13 11:02
 */

@Stable
class MapWidgetState(
  initialScale: Float = 1f,
  initialOffset: Offset = Offset.Zero,
  initialContainer: IntSize = IntSize.Zero,
  isLock: Boolean = false
) {
  /** 平移缩放的几何与动画由公共组件承担，这里只保留地图自身的业务状态 */
  val transform = SubsamplingTransformState(
    initialScale = initialScale,
    initialOffset = initialOffset,
    minScale = 1f,
    maxScale = 15f,
    animationDurationMillis = 800,
    animationEasing = LinearOutSlowInEasing,
  ).apply { container = initialContainer }

  // 盒子尺寸以及中心坐标
  var container: IntSize
    get() = transform.container
    set(value) {
      transform.container = value
    }
  val center: Offset get() = transform.center
  var isLock by mutableStateOf(isLock)

  // 暴露给外部的scale
  val scale: Float get() = transform.scale

  // 暴露给外部的offset
  val offset: Offset get() = transform.offset

  // 停止动画
  fun stop() = transform.stop()

  // 带动画的修改
  suspend fun animateScale(scale: Float = this.scale) = transform.animateScale(scale)

  suspend fun animateOffset(offset: Offset = this.offset) = transform.animateOffset(offset)
}

@Composable
fun rememberMapWidgetState(
  initialScale: Float = 1f,
  initialOffset: Offset = Offset.Zero
) = remember { MapWidgetState(initialScale, initialOffset) }
