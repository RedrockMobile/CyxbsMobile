package com.cyxbs.components.view.subsampling.gesture

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.cyxbs.components.view.subsampling.SubsamplingCanvas
import com.cyxbs.components.view.subsampling.SubsamplingConfig
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import com.cyxbs.components.view.subsampling.rememberSubsamplingState

/**
 * 把分片画布与 [transform] 组合成可直接使用的「可平移缩放的大图」。
 *
 * 负责：解码状态与视口的绑定、容器尺寸与图片尺寸回写到 [transform]、
 * 内层画布的居中缩放布局。手势与业务覆盖层由调用方通过 [modifier] 与 [content] 提供，
 * 这样锁定、单击/双击语义、marker 图层的差异仍留在各自业务模块内。
 *
 * @param source 图片数据源，为 null 时不显示内容
 * @param transform 平移缩放状态，图片尺寸会由本组件回写
 * @param modifier 作用于最外层容器，通常在这里挂手势
 * @param config 分片解码配置
 * @param onContentSizeChanged 内层图片画布（未缩放尺寸）变化回调
 * @param onError 解码器初始化失败时的错误回调
 * @param content 叠加在画布之上的内容，例如地图锚点或 marker 图层
 */
@Composable
fun SubsamplingTransformCanvas(
  source: SubsamplingImageSource?,
  transform: SubsamplingTransformState,
  modifier: Modifier = Modifier,
  config: SubsamplingConfig = SubsamplingConfig.Default,
  onContentSizeChanged: (IntSize) -> Unit = {},
  onError: ((Throwable) -> Unit)? = null,
  content: @Composable () -> Unit = {},
) {
  val state = rememberSubsamplingState(
    source = source,
    viewport = { transform.viewport() },
    config = config,
    onError = onError,
  )
  val imageSize = state.intrinsicSize
  val ratio = if (imageSize.width > 0 && imageSize.height > 0) {
    imageSize.width.toFloat() / imageSize.height.toFloat()
  } else {
    0f
  }
  SideEffect {
    if (transform.imageSize != imageSize) {
      transform.imageSize = imageSize
    }
  }
  // 图片就绪前不渲染容器，避免尺寸未知时的手势换算与锚点错位
  if (ratio <= 0f) return

  Box(
    modifier = modifier.onSizeChanged {
      if (transform.container != it) {
        transform.container = it
      }
    }
  ) {
    Box(
      modifier = Modifier
        .graphicsLayer {
          translationX = transform.offset.x
          translationY = transform.offset.y
          scaleX = transform.scale
          scaleY = transform.scale
        }
        .fillMaxWidth()
        .aspectRatio(ratio)
        .onSizeChanged(onContentSizeChanged)
        .align(Alignment.Center)
    ) {
      if (transform.container.width > 0 && transform.container.height > 0) {
        SubsamplingCanvas(state = state)
        content()
      }
    }
  }
}
