package com.cyxbs.components.view.subsampling

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * 超大图分片纯绘制画布组件。
 *
 * 渲染特性：
 * 1. Draw 阶段仅读取 [SubsamplingState.renderSnapshot] 不可变快照，零业务调度、零协程分配；
 * 2. 依次绘制「常驻缩略底图 -> 跨采样率过渡背景瓦片 -> 当前高清前景瓦片」，彻底杜绝白屏与闪糊；
 * 3. 相邻瓦片通过统一的整数像素映射公式计算边界，在外层 `graphicsLayer` 高倍放大下严丝合缝无接缝。
 */
@Composable
fun SubsamplingCanvas(
  state: SubsamplingState,
  modifier: Modifier = Modifier,
) {
  Canvas(modifier = modifier.fillMaxSize()) {
    val snapshot = state.renderSnapshot
    val imgWidth = snapshot.imageSize.width
    val imgHeight = snapshot.imageSize.height
    val canvasWidth = size.width
    val canvasHeight = size.height
    if (imgWidth <= 0 || imgHeight <= 0 || canvasWidth <= 0f || canvasHeight <= 0f) {
      return@Canvas
    }

    if (!snapshot.isViewportFullyCovered) {
      snapshot.thumbnail?.let { baseBitmap ->
        drawImage(
          image = baseBitmap,
          dstOffset = IntOffset.Zero,
          dstSize = IntSize(
            width = canvasWidth.roundToInt().coerceAtLeast(1),
            height = canvasHeight.roundToInt().coerceAtLeast(1),
          ),
          filterQuality = FilterQuality.Low,
        )
      }

      for (tile in snapshot.backgroundTiles) {
        drawAlignedTile(tile, imgWidth, imgHeight, canvasWidth, canvasHeight)
      }
    }

    for (tile in snapshot.foregroundTiles) {
      drawAlignedTile(tile, imgWidth, imgHeight, canvasWidth, canvasHeight)
    }
  }
}

private fun DrawScope.drawAlignedTile(
  tile: RenderedTile,
  imageWidth: Int,
  imageHeight: Int,
  canvasWidth: Float,
  canvasHeight: Float,
) {
  // 相邻瓦片共享相同的 srcRect 边界值，通过同一浮点转整数公式可确保前一块 right 与后一块 left 完全相等，无 1px 裂缝
  val left = ((tile.srcRect.left.toDouble() / imageWidth.toDouble()) * canvasWidth.toDouble()).roundToInt()
  val top = ((tile.srcRect.top.toDouble() / imageHeight.toDouble()) * canvasHeight.toDouble()).roundToInt()
  val right = ((tile.srcRect.right.toDouble() / imageWidth.toDouble()) * canvasWidth.toDouble()).roundToInt()
  val bottom = ((tile.srcRect.bottom.toDouble() / imageHeight.toDouble()) * canvasHeight.toDouble()).roundToInt()

  val dstW = right - left
  val dstH = bottom - top
  if (dstW <= 0 || dstH <= 0) return

  drawImage(
    image = tile.bitmap,
    dstOffset = IntOffset(left, top),
    dstSize = IntSize(dstW, dstH),
    filterQuality = FilterQuality.Low,
  )
}
