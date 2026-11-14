package com.cyxbs.pages.map.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.cyxbs.components.view.subsampling.SubsamplingCanvas
import com.cyxbs.components.view.subsampling.SubsamplingConfig
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import com.cyxbs.components.view.subsampling.SubsamplingViewport
import com.cyxbs.components.view.subsampling.rememberSubsamplingState
import com.cyxbs.pages.map.util.actualOffset
import com.cyxbs.pages.map.util.detectScrollZoomGestures
import com.cyxbs.pages.map.util.detectTransformGestures

/**
 * @Desc : 加载Map组件
 * @Author : zzx
 * @Date : 2025/11/11 21:18
 */

private val MapSubsamplingConfig = SubsamplingConfig.Default.copy(preferRgb565 = true)

/**
 * 地图大图加载的主要组件
 * @param source 地图图片数据源，推荐传入本地缓存文件以按需分片解码
 * @param mapWidgetState 地图状态的统一管理处
 * @param onMapWidgetStateChange 地图状态改变
 * @param onClick 点击回调
 * @param onDoubleClick 双击回调
 * @param anchorContent 锚点信息的Composable
 */
@Composable
fun MapImageLoad(
  source: SubsamplingImageSource?,
  mapWidgetState: MapWidgetState,
  onMapContainerChange: (size: IntSize) -> Unit,
  onMapWidgetStateChange: (scale: Float, offset: Offset) -> Unit,
  onClick: (offset: Offset) -> Unit,
  onDoubleClick: (offset: Offset) -> Unit,
  anchorContent: @Composable () -> Unit
) {
  // 图片宽高比只在解码器就绪后可知，通过持有者让视口换算读取到最新值而不触发重组
  val ratioHolder = remember { mutableStateOf(0f) }
  val state = rememberSubsamplingState(
    source = source,
    viewport = {
      val ratio = ratioHolder.value
      if (ratio > 0f) {
        SubsamplingViewport.fromCenteredAspectRatio(
          containerSize = mapWidgetState.container,
          imageAspectRatio = ratio,
          scale = mapWidgetState.scale,
          offset = mapWidgetState.offset
        )
      } else {
        SubsamplingViewport.Empty
      }
    },
    config = MapSubsamplingConfig
  )
  val imageSize = state.intrinsicSize
  val ratio = if (imageSize.width > 0 && imageSize.height > 0) {
    imageSize.width.toFloat() / imageSize.height.toFloat()
  } else {
    0f
  }
  SideEffect {
    ratioHolder.value = ratio
  }
  if (ratio <= 0f) return

  Box(
    modifier = Modifier
      .fillMaxSize()
      .onSizeChanged {
        if (mapWidgetState.container != it) {
          mapWidgetState.container = it
        }
      }
      .pointerInput(Unit) {
        mapWidgetState.stop()
        // 检测desktop下的滚轮放缩
        detectScrollZoomGestures { centroid, zoom ->
          if (mapWidgetState.isLock) return@detectScrollZoomGestures
          val oldScale = mapWidgetState.scale
          // 放大比例的约束范围
          val newScale = (oldScale * zoom).coerceIn(1f, 15f)
          val ratioScale = newScale / oldScale
          // 手指相对容器中心的OffSet
          val offCenter = centroid - mapWidgetState.center
          val realOffset = mapWidgetState.offset * ratioScale + offCenter * (1f - ratioScale)

          onMapWidgetStateChange(
            newScale,
            actualOffset(ratio, mapWidgetState.container, realOffset, newScale)
          )
        }
      }
      .pointerInput(Unit) {
        mapWidgetState.stop()
        detectTransformGestures(
          onTap = onClick,
          onDoubleTap = onDoubleClick
        ) { centroid, pan, zoom, _, _ ->
          if (mapWidgetState.isLock) return@detectTransformGestures true
          val oldScale = mapWidgetState.scale
          // 放大比例的约束范围
          val newScale = (oldScale * zoom).coerceIn(1f, 15f)
          val ratioScale = newScale / oldScale
          // 手指相对容器中心的OffSet
          val offCenter = centroid - mapWidgetState.center
          /*
          如果直接使用(offset.value+offset)，默认是以图片中心进行缩放，会导致手指中心点会"跑"出屏幕外。
          解决思路就是让他"跑回来"
          offset*ratioScale先将当前偏移值*放大的比例，然后他需要跑回来的距离就是目前的位置减去原来的位置
          就是-(offCenter*ratioScale-offCenter)
           */
          val realOffset = mapWidgetState.offset * ratioScale + offCenter * (1f - ratioScale)
          onMapWidgetStateChange(
            newScale,
            actualOffset(ratio, mapWidgetState.container, realOffset + pan, newScale)
          )
          true
        }
      }
  ) {
    Box(
      modifier = Modifier
        .graphicsLayer {
          translationX = mapWidgetState.offset.x
          translationY = mapWidgetState.offset.y
          scaleX = mapWidgetState.scale
          scaleY = mapWidgetState.scale
        }
        .fillMaxWidth()
        .aspectRatio(ratio)
        .onSizeChanged {
          onMapContainerChange(it)
        }
        .align(Alignment.Center)
    ) {
      // 容器尺寸确定后再渲染内容，避免锚点在地图尺寸未知的第一帧错位
      if (mapWidgetState.container.width > 0 && mapWidgetState.container.height > 0) {
        SubsamplingCanvas(state = state)
        anchorContent()
      }
    }
  }
}
