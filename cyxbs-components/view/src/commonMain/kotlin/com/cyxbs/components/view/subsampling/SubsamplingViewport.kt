package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntSize

/**
 * 大图分片画布的当前视口描述。
 *
 * @param scale 当前相对基础布局尺寸的缩放倍率
 * @param baseContentSize 未缩放前图片画布在容器中的基础布局像素尺寸（用于精确计算物理像素采样率）
 * @param visibleNormalizedRect 当前屏幕可见区域映射回原图的归一化矩形（各边范围 0f..1f）
 */
@Immutable
data class SubsamplingViewport(
  val scale: Float,
  val baseContentSize: Size,
  val visibleNormalizedRect: Rect,
) {
  val isEmpty: Boolean
    get() = scale <= 0f ||
      baseContentSize.width <= 0f ||
      baseContentSize.height <= 0f ||
      visibleNormalizedRect.width <= 0f ||
      visibleNormalizedRect.height <= 0f

  companion object {
    val Empty = SubsamplingViewport(
      scale = 1f,
      baseContentSize = Size.Zero,
      visibleNormalizedRect = Rect.Zero,
    )

    /**
     * 针对最常见的「外层全屏容器 + 内层 fillMaxWidth().aspectRatio(ratio).align(Alignment.Center) + graphicsLayer」
     * 布局结构，一键计算当前可见归一化视口。
     */
    fun fromCenteredAspectRatio(
      containerSize: IntSize,
      imageAspectRatio: Float,
      scale: Float,
      offset: Offset,
      transformOrigin: TransformOrigin = TransformOrigin.Center,
    ): SubsamplingViewport {
      if (containerSize.width <= 0 || containerSize.height <= 0 || imageAspectRatio <= 0f || scale <= 0f) {
        return Empty
      }
      val contentWidth = containerSize.width.toFloat()
      val contentHeight = contentWidth / imageAspectRatio
      return fromTransform(
        containerSize = containerSize,
        contentSize = Size(contentWidth, contentHeight),
        scale = scale,
        offset = offset,
        transformOrigin = transformOrigin,
      )
    }

    /**
     * 根据外层视口容器尺寸 [containerSize]、未缩放内容尺寸 [contentSize] 以及 `graphicsLayer`
     * 施加的 [scale]、[offset] 与 [transformOrigin]，反推当前可见归一化区域。
     *
     * 变换正公式：`screenPos = contentTopLeft + pivot + offset + scale * (localPos - pivot)`
     * 反解公式：`localPos = pivot + (screenPos - contentTopLeft - pivot - offset) / scale`
     */
    fun fromTransform(
      containerSize: IntSize,
      contentSize: Size,
      scale: Float,
      offset: Offset,
      contentTopLeft: Offset = Offset(
        x = (containerSize.width - contentSize.width) / 2f,
        y = (containerSize.height - contentSize.height) / 2f,
      ),
      transformOrigin: TransformOrigin = TransformOrigin.Center,
    ): SubsamplingViewport {
      if (
        containerSize.width <= 0 ||
        containerSize.height <= 0 ||
        contentSize.width <= 0f ||
        contentSize.height <= 0f ||
        scale <= 0f
      ) {
        return Empty
      }

      val pivotX = contentSize.width * transformOrigin.pivotFractionX
      val pivotY = contentSize.height * transformOrigin.pivotFractionY

      val originScreenX = contentTopLeft.x + pivotX + offset.x
      val originScreenY = contentTopLeft.y + pivotY + offset.y

      val localLeft = pivotX + (0f - originScreenX) / scale
      val localTop = pivotY + (0f - originScreenY) / scale
      val localRight = pivotX + (containerSize.width.toFloat() - originScreenX) / scale
      val localBottom = pivotY + (containerSize.height.toFloat() - originScreenY) / scale

      val leftNorm = (localLeft / contentSize.width).coerceIn(0f, 1f)
      val topNorm = (localTop / contentSize.height).coerceIn(0f, 1f)
      val rightNorm = (localRight / contentSize.width).coerceIn(0f, 1f)
      val bottomNorm = (localBottom / contentSize.height).coerceIn(0f, 1f)

      if (rightNorm <= leftNorm || bottomNorm <= topNorm) {
        return SubsamplingViewport(
          scale = scale,
          baseContentSize = contentSize,
          visibleNormalizedRect = Rect.Zero,
        )
      }

      return SubsamplingViewport(
        scale = scale,
        baseContentSize = contentSize,
        visibleNormalizedRect = Rect(
          left = leftNorm,
          top = topNorm,
          right = rightNorm,
          bottom = bottomNorm,
        ),
      )
    }
  }
}
