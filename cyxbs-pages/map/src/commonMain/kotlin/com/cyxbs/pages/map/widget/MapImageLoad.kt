package com.cyxbs.pages.map.widget

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import cyxbsmobile.cyxbs_pages.map.generated.resources.Res
import cyxbsmobile.cyxbs_pages.map.generated.resources.map_ic_placeholder
import io.github.tilestream.subsampling.SubsamplingConfig
import io.github.tilestream.subsampling.SubsamplingImageSource
import io.github.tilestream.subsampling.gesture.SubsamplingTransformCanvas
import io.github.tilestream.subsampling.gesture.detectSubsamplingGestures
import io.github.tilestream.subsampling.gesture.detectSubsamplingScrollGestures
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.imageResource

/**
 * @Desc : 加载Map组件
 * @Author : zzx
 * @Date : 2025/11/11 21:18
 */

private val MapSubsamplingConfig = SubsamplingConfig.Default.copy(
  preferRgb565 = true,
  thumbnailMaxDimension = 2048,
)

/**
 * 地图大图加载的主要组件
 *
 * 分片解码、平移缩放几何与布局都由 [SubsamplingTransformCanvas] 承担，
 * 这里只保留地图的交互语义：锁定状态下不响应手势，单击/双击交给业务处理。
 *
 * @param source 地图图片数据源，推荐传入本地缓存文件以按需分片解码
 * @param mapWidgetState 地图状态的统一管理处
 * @param onMapContainerChange 地图图片画布尺寸变化回调
 * @param onClick 点击回调
 * @param onDoubleClick 双击回调
 * @param anchorContent 锚点信息的Composable
 */
@Composable
fun MapImageLoad(
  source: SubsamplingImageSource?,
  mapWidgetState: MapWidgetState,
  onMapContainerChange: (size: IntSize) -> Unit,
  onClick: (offset: Offset) -> Unit,
  onDoubleClick: (offset: Offset) -> Unit,
  onError: ((Throwable) -> Unit)? = null,
  anchorContent: @Composable () -> Unit
) {
  val flingScope = rememberCoroutineScope()
  val placeholder = imageResource(Res.drawable.map_ic_placeholder)
  SubsamplingTransformCanvas(
    source = source,
    transform = mapWidgetState.transform,
    config = MapSubsamplingConfig,
    placeholder = placeholder,
    onContentSizeChanged = onMapContainerChange,
    onError = onError,
    modifier = Modifier
      .fillMaxSize()
      .pointerInput(Unit) {
        // 桌面端鼠标滚轮与触控板双指滚动：以指针位置为焦点缩放
        detectSubsamplingScrollGestures { centroid, zoom ->
          if (mapWidgetState.isLock) return@detectSubsamplingScrollGestures false
          mapWidgetState.transform.applyGesture(centroid, Offset.Zero, zoom)
          true
        }
      }
      .pointerInput(Unit) {
        detectSubsamplingGestures(
          gestureStart = { mapWidgetState.stop() },
          onTap = onClick,
          onDoubleTap = onDoubleClick,
          onFling = { velocity ->
            if (!mapWidgetState.isLock) {
              flingScope.launch { mapWidgetState.transform.fling(velocity) }
            }
          },
        ) { centroid, pan, zoom, _, _ ->
          if (mapWidgetState.isLock) return@detectSubsamplingGestures true
          mapWidgetState.transform.applyGesture(centroid, pan, zoom)
          true
        }
      },
    content = anchorContent
  )
}
