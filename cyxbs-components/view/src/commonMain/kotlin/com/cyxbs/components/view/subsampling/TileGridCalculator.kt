package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 唯一标识金字塔中某一层级的一块瓦片 */
@Immutable
internal data class TileKey(
  val sampleSize: Int,
  val row: Int,
  val col: Int,
)

/** 单块瓦片的几何规格描述（工作于正向展示空间） */
@Immutable
internal data class TileSpec(
  val key: TileKey,
  val srcRect: IntRect,
  val normalizedRect: Rect,
)

/**
 * 固定像素瓦片金字塔采样率与网格计算纯函数集。
 */
internal object TileGridCalculator {

  /**
   * 根据原图尺寸、未缩放基础显示尺寸以及当前缩放倍率，计算最优的 `2^k` 降采样倍数。
   *
   * 保证解码后的瓦片像素密度不低于当前屏幕显示像素密度（最小为 1）。
   */
  fun calculateSampleSize(
    imageSize: IntSize,
    baseContentSize: Size,
    scale: Float,
  ): Int {
    if (
      imageSize.width <= 0 ||
      imageSize.height <= 0 ||
      baseContentSize.width <= 0f ||
      baseContentSize.height <= 0f ||
      scale <= 0f
    ) {
      return 1
    }
    val displayWidth = baseContentSize.width * scale
    val displayHeight = baseContentSize.height * scale
    val widthRatio = imageSize.width.toFloat() / displayWidth
    val heightRatio = imageSize.height.toFloat() / displayHeight
    val targetRatio = min(widthRatio, heightRatio)
    return floorToPowerOfTwo(targetRatio)
  }

  /**
   * 计算常驻缩略底图的 `2^k` 采样率，使其解码后最长边不超过 [maxDimension]。
   */
  fun calculateThumbnailSampleSize(
    imageSize: IntSize,
    maxDimension: Int,
  ): Int {
    if (imageSize.width <= 0 || imageSize.height <= 0 || maxDimension <= 0) return 1
    val maxImageSide = max(imageSize.width, imageSize.height)
    var sampleSize = 1
    while (maxImageSide / sampleSize > maxDimension) {
      sampleSize = sampleSize shl 1
    }
    return sampleSize
  }

  /**
   * 为指定 [sampleSize] 构建固定解码跨度 [tileSize] 的瓦片网格。
   *
   * 在源图坐标系中，每块标准瓦片跨度为 `tileSize * sampleSize`，解码后尺寸恒定不超过 `tileSize × tileSize`。
   */
  fun buildTileGrid(
    imageSize: IntSize,
    sampleSize: Int,
    tileSize: Int,
  ): List<TileSpec> {
    if (imageSize.width <= 0 || imageSize.height <= 0 || sampleSize <= 0 || tileSize <= 0) {
      return emptyList()
    }
    val step = (tileSize.toLong() * sampleSize.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val cols = (imageSize.width + step - 1) / step
    val rows = (imageSize.height + step - 1) / step
    val invWidth = 1f / imageSize.width.toFloat()
    val invHeight = 1f / imageSize.height.toFloat()

    val result = ArrayList<TileSpec>(rows * cols)
    for (row in 0 until rows) {
      val top = row * step
      val bottom = min(imageSize.height, top + step)
      for (col in 0 until cols) {
        val left = col * step
        val right = min(imageSize.width, left + step)
        if (right > left && bottom > top) {
          result.add(
            TileSpec(
              key = TileKey(sampleSize = sampleSize, row = row, col = col),
              srcRect = IntRect(left = left, top = top, right = right, bottom = bottom),
              normalizedRect = Rect(
                left = left * invWidth,
                top = top * invHeight,
                right = right * invWidth,
                bottom = bottom * invHeight,
              ),
            )
          )
        }
      }
    }
    return result
  }

  /**
   * 筛选与当前可见区域（含预加载外扩边距）相交的瓦片，并按距视口中心由近及远排序，
   * 确保用户视线中心瓦片最先解码上屏。
   */
  fun selectVisibleTiles(
    grid: List<TileSpec>,
    visibleNormalizedRect: Rect,
    preloadMarginFraction: Float,
  ): List<TileSpec> {
    if (grid.isEmpty() || visibleNormalizedRect.isEmpty) return emptyList()

    val marginX = visibleNormalizedRect.width * preloadMarginFraction.coerceAtLeast(0f)
    val marginY = visibleNormalizedRect.height * preloadMarginFraction.coerceAtLeast(0f)
    val expandedRect = Rect(
      left = (visibleNormalizedRect.left - marginX).coerceIn(0f, 1f),
      top = (visibleNormalizedRect.top - marginY).coerceIn(0f, 1f),
      right = (visibleNormalizedRect.right + marginX).coerceIn(0f, 1f),
      bottom = (visibleNormalizedRect.bottom + marginY).coerceIn(0f, 1f),
    )

    val centerX = visibleNormalizedRect.center.x
    val centerY = visibleNormalizedRect.center.y

    return grid
      .filter { spec -> spec.normalizedRect.overlaps(expandedRect) }
      .sortedBy { spec ->
        val tileCenter = spec.normalizedRect.center
        hypot(tileCenter.x - centerX, tileCenter.y - centerY)
      }
  }

  internal fun floorToPowerOfTwo(ratio: Float): Int {
    if (ratio <= 1f || !ratio.isFinite()) return 1
    val intRatio = ratio.toInt().coerceAtLeast(1)
    return intRatio.takeHighestOneBit()
  }
}
