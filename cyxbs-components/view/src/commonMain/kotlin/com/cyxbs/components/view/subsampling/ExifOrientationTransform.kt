package com.cyxbs.components.view.subsampling

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

/**
 * 标准 EXIF 旋转与镜像变换工具（目前覆盖常规拍摄与制图常见的正交旋转 0/90/180/270 度）。
 *
 * 上层网格与渲染统一工作在应用旋转后的「正向展示空间（Display Space）」，
 * 平台解码器在调用底层未旋转原图切片前，通过 [displayToRawRect] 逆映射回原始图像坐标，
 * 解码出小瓦片后再按 [rotationDegrees] 正向旋转即可。
 */
internal object ExifOrientationTransform {

  /** 将编码原始尺寸转换为旋转后的正向展示尺寸 */
  fun rawToDisplaySize(rawSize: IntSize, rotationDegrees: Int): IntSize {
    val normalized = normalizeRotation(rotationDegrees)
    return if (normalized == 90 || normalized == 270) {
      IntSize(width = rawSize.height, height = rawSize.width)
    } else {
      rawSize
    }
  }

  /**
   * 将正向展示空间下的矩形 [displayRect] 逆映射回未旋转的原始像素空间（[rawSize] 为未旋转宽高）。
   */
  fun displayToRawRect(
    displayRect: IntRect,
    rawSize: IntSize,
    rotationDegrees: Int,
  ): IntRect {
    val normalized = normalizeRotation(rotationDegrees)
    val rawW = rawSize.width
    val rawH = rawSize.height
    val mapped = when (normalized) {
      90 -> IntRect(
        left = displayRect.top,
        top = rawH - displayRect.right,
        right = displayRect.bottom,
        bottom = rawH - displayRect.left,
      )
      180 -> IntRect(
        left = rawW - displayRect.right,
        top = rawH - displayRect.bottom,
        right = rawW - displayRect.left,
        bottom = rawH - displayRect.top,
      )
      270 -> IntRect(
        left = rawW - displayRect.bottom,
        top = displayRect.left,
        right = rawW - displayRect.top,
        bottom = displayRect.right,
      )
      else -> displayRect
    }
    return IntRect(
      left = mapped.left.coerceIn(0, rawW),
      top = mapped.top.coerceIn(0, rawH),
      right = mapped.right.coerceIn(0, rawW),
      bottom = mapped.bottom.coerceIn(0, rawH),
    )
  }

  fun normalizeRotation(degrees: Int): Int {
    val mod = ((degrees % 360) + 360) % 360
    return when (mod) {
      90, 180, 270 -> mod
      else -> 0
    }
  }
}
