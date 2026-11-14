package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import kotlin.math.ceil
import kotlin.math.max

private const val WEB_MAX_BACKING_DIMENSION = 4096

internal actual suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder = WebRegionDecoder.create(source)

/**
 * Web (JS / WasmJs) 平台降采样安全兜底解码器。
 *
 * 浏览器沙盒无原生区域文件解码器，初始化时使用 Skia [Codec] 将超大图受控缩放至不超过
 * [WEB_MAX_BACKING_DIMENSION] 的后备位图，防止超万像素原图撑爆浏览器 Canvas / Wasm 堆内存。
 */
private class WebRegionDecoder private constructor(
  override val imageSize: IntSize,
  private val backingImage: Image,
  private val backingScaleX: Float,
  private val backingScaleY: Float,
) : RegionDecoder {

  private var closed = false

  override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap? {
    if (closed || backingImage.isClosed) return null
    if (region.width <= 0 || region.height <= 0) return null

    val step = sampleSize.coerceAtLeast(1)
    val outW = ceil(region.width.toDouble() / step).toInt().coerceAtLeast(1)
    val outH = ceil(region.height.toDouble() / step).toInt().coerceAtLeast(1)

    val srcRect = Rect.makeLTRB(
      l = region.left * backingScaleX,
      t = region.top * backingScaleY,
      r = region.right * backingScaleX,
      b = region.bottom * backingScaleY,
    )
    val dstRect = Rect.makeWH(outW.toFloat(), outH.toFloat())

    val tileBitmap = Bitmap().apply {
      allocN32Pixels(outW, outH)
    }
    val canvas = Canvas(tileBitmap)
    canvas.drawImageRect(backingImage, srcRect, dstRect)
    tileBitmap.setImmutable()
    return tileBitmap.asComposeImageBitmap()
  }

  override fun close() {
    if (closed) return
    closed = true
    if (!backingImage.isClosed) {
      backingImage.close()
    }
  }

  companion object {
    fun create(source: SubsamplingImageSource): WebRegionDecoder {
      val bytes = when (source) {
        is SubsamplingImageSource.Bytes -> source.bytes
        is SubsamplingImageSource.File -> {
          throw UnsupportedOperationException("SubsamplingImageSource.File is not supported on Web target")
        }
      }
      require(bytes.isNotEmpty()) { "Empty image byte array on Web target" }

      val data = Data.makeFromBytes(bytes)
      val codec = Codec.makeFromData(data)
      try {
        val rawW = codec.width
        val rawH = codec.height
        require(rawW > 0 && rawH > 0) { "Invalid Web image dimensions: ${rawW}x${rawH}" }

        val maxSide = max(rawW, rawH)
        val scale = if (maxSide > WEB_MAX_BACKING_DIMENSION) {
          WEB_MAX_BACKING_DIMENSION.toFloat() / maxSide.toFloat()
        } else {
          1f
        }
        val targetW = (rawW * scale).toInt().coerceAtLeast(1)
        val targetH = (rawH * scale).toInt().coerceAtLeast(1)

        val fullBitmap = Bitmap().apply {
          allocN32Pixels(rawW, rawH)
        }
        codec.readPixels(fullBitmap)

        val backingImage = if (scale < 1f) {
          val scaledBitmap = Bitmap().apply {
            allocN32Pixels(targetW, targetH)
          }
          val fullImg = Image.makeFromBitmap(fullBitmap)
          try {
            Canvas(scaledBitmap).drawImageRect(
              fullImg,
              Rect.makeWH(rawW.toFloat(), rawH.toFloat()),
              Rect.makeWH(targetW.toFloat(), targetH.toFloat()),
            )
          } finally {
            fullImg.close()
            fullBitmap.close()
          }
          scaledBitmap.setImmutable()
          val result = Image.makeFromBitmap(scaledBitmap)
          scaledBitmap.close()
          result
        } else {
          fullBitmap.setImmutable()
          val result = Image.makeFromBitmap(fullBitmap)
          fullBitmap.close()
          result
        }

        // Codec.readPixels 默认已根据 EncodedOrigin 处理部分方向；获取实际展示尺寸
        val imageSize = IntSize(rawW, rawH)
        return WebRegionDecoder(
          imageSize = imageSize,
          backingImage = backingImage,
          backingScaleX = backingImage.width.toFloat() / rawW.toFloat(),
          backingScaleY = backingImage.height.toFloat() / rawH.toFloat(),
        )
      } finally {
        codec.close()
        data.close()
      }
    }
  }
}
