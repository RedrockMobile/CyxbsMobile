package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val SKIA_MAX_BACKING_DIMENSION = 4096

/**
 * 基于 Skia 的受控降采样区域解码器（供 Web JS/WasmJs 等无系统流式区域解码器的平台使用）。
 *
 * 内存峰值控制策略：
 * 1. 当图片最长边超过 [maxBackingDimension] 时，对支持原生缩放的编码格式（WebP 任意比例、JPEG `k/8` IDCT 硬件降采样）
 *    直接通过 [Codec.readPixels] 解码至缩小尺寸，避免分配 `rawW * rawH * 4` 的原图全尺寸位图；
 * 2. 对不支持 [Codec] 缩放的格式（如 PNG，Skiko 未暴露逐行 scanline API），回退至惰性 [Image.makeFromEncoded]
 *    配合 [Image.scalePixels]（`cache = false`），消除全图二次拷贝并禁止写入 Skia 全局 `ResourceCache`，
 *    但解码瞬间在 Skia 内部仍会产生单份原图临时缓冲；
 * 3. 初始化阶段统一完成 [EncodedOrigin] 方向校正并将后备位图标记为 immutable，零拷贝转为 [Image] 常驻。
 */
internal class SkiaRegionDecoder private constructor(
  override val imageSize: IntSize,
  private val backingImage: Image,
  private val backingScaleX: Float,
  private val backingScaleY: Float,
) : RegionDecoder {

  private var closed = false

  override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap? {
    if (closed || backingImage.isClosed) return null

    val left = region.left.coerceIn(0, imageSize.width)
    val top = region.top.coerceIn(0, imageSize.height)
    val right = region.right.coerceIn(0, imageSize.width)
    val bottom = region.bottom.coerceIn(0, imageSize.height)
    val clampedWidth = right - left
    val clampedHeight = bottom - top
    if (clampedWidth <= 0 || clampedHeight <= 0) return null

    val step = sampleSize.coerceAtLeast(1)
    val outW = ceil(clampedWidth.toDouble() / step).toInt().coerceAtLeast(1)
    val outH = ceil(clampedHeight.toDouble() / step).toInt().coerceAtLeast(1)

    val srcRect = Rect.makeLTRB(
      l = left * backingScaleX,
      t = top * backingScaleY,
      r = right * backingScaleX,
      b = bottom * backingScaleY,
    )
    val dstRect = Rect.makeWH(outW.toFloat(), outH.toFloat())

    val tileBitmap = allocZeroedN32Bitmap(outW, outH)
    val canvas = Canvas(tileBitmap)
    val paint = Paint().apply { blendMode = BlendMode.SRC }
    try {
      canvas.drawImageRect(backingImage, srcRect, dstRect, SamplingMode.LINEAR, paint, true)
    } finally {
      paint.close()
      canvas.close()
    }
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
    fun create(
      source: SubsamplingImageSource,
      maxBackingDimension: Int = SKIA_MAX_BACKING_DIMENSION,
    ): SkiaRegionDecoder {
      val bytes = when (source) {
        is SubsamplingImageSource.Bytes -> source.bytes
        is SubsamplingImageSource.File -> {
          throw UnsupportedOperationException("SubsamplingImageSource.File is not supported on Web target")
        }
      }
      require(bytes.isNotEmpty()) { "Empty image byte array" }
      require(maxBackingDimension > 0) { "maxBackingDimension must be > 0, got $maxBackingDimension" }

      var rawW = 0
      var rawH = 0
      var origin = EncodedOrigin.TOP_LEFT
      var backingImage: Image? = null

      val data = Data.makeFromBytes(bytes)
      val codec = Codec.makeFromData(data)
      try {
        rawW = codec.width
        rawH = codec.height
        require(rawW > 0 && rawH > 0) { "Invalid image dimensions: ${rawW}x${rawH}" }

        origin = codec.encodedOrigin.let {
          if (it == EncodedOrigin.UNUSED) EncodedOrigin.TOP_LEFT else it
        }
        val swapWH = origin.swapsWidthHeight()
        val displayW = if (swapWH) rawH else rawW
        val displayH = if (swapWH) rawW else rawH

        val maxSide = max(rawW, rawH)
        val scale = if (maxSide > maxBackingDimension) {
          maxBackingDimension.toFloat() / maxSide.toFloat()
        } else {
          1f
        }
        val targetRawW = (rawW * scale).roundToInt().coerceIn(1, maxBackingDimension)
        val targetRawH = (rawH * scale).roundToInt().coerceIn(1, maxBackingDimension)
        val targetDisplayW = if (swapWH) targetRawH else targetRawW
        val targetDisplayH = if (swapWH) targetRawW else targetRawH

        backingImage = when {
          scale >= 1f && origin == EncodedOrigin.TOP_LEFT -> {
            decodeDirectWithCodec(codec, rawW, rawH)
          }
          scale < 1f -> {
            tryDecodeScaledWithCodec(
              codec = codec,
              format = codec.encodedImageFormat,
              rawW = rawW,
              rawH = rawH,
              scale = scale,
              targetRawW = targetRawW,
              targetRawH = targetRawH,
              targetDisplayW = targetDisplayW,
              targetDisplayH = targetDisplayH,
              origin = origin,
            )
          }
          else -> null
        }

        if (backingImage != null) {
          return buildDecoder(displayW, displayH, backingImage)
        }
      } finally {
        codec.close()
        data.close()
      }

      // 回退路径（如超大图 PNG 或需 EXIF 变换的无缩放格式）：先释放上面的 Codec/Data，再用惰性 Image 一步缩放到目标尺寸
      val swapWH = origin.swapsWidthHeight()
      val displayW = if (swapWH) rawH else rawW
      val displayH = if (swapWH) rawW else rawH
      val maxSide = max(displayW, displayH)
      val scale = if (maxSide > maxBackingDimension) {
        maxBackingDimension.toFloat() / maxSide.toFloat()
      } else {
        1f
      }
      val targetDisplayW = (displayW * scale).roundToInt().coerceIn(1, maxBackingDimension)
      val targetDisplayH = (displayH * scale).roundToInt().coerceIn(1, maxBackingDimension)

      val fallbackImage = decodeScaledViaDeferredImage(bytes, targetDisplayW, targetDisplayH)
      return buildDecoder(displayW, displayH, fallbackImage)
    }

    private fun buildDecoder(
      displayW: Int,
      displayH: Int,
      backingImage: Image,
    ): SkiaRegionDecoder = SkiaRegionDecoder(
      imageSize = IntSize(displayW, displayH),
      backingImage = backingImage,
      backingScaleX = backingImage.width.toFloat() / displayW.toFloat(),
      backingScaleY = backingImage.height.toFloat() / displayH.toFloat(),
    )

    private fun decodeDirectWithCodec(codec: Codec, width: Int, height: Int): Image? {
      val bitmap = allocZeroedN32Bitmap(width, height)
      return try {
        codec.readPixels(bitmap)
        bitmap.setImmutable()
        Image.makeFromBitmap(bitmap)
      } catch (_: IllegalArgumentException) {
        null
      } finally {
        bitmap.close()
      }
    }

    private fun tryDecodeScaledWithCodec(
      codec: Codec,
      format: EncodedImageFormat,
      rawW: Int,
      rawH: Int,
      scale: Float,
      targetRawW: Int,
      targetRawH: Int,
      targetDisplayW: Int,
      targetDisplayH: Int,
      origin: EncodedOrigin,
    ): Image? {
      val candidateSizes: List<IntSize> = when (format) {
        EncodedImageFormat.WEBP -> listOf(IntSize(targetRawW, targetRawH))
        EncodedImageFormat.JPEG -> buildJpegScaledCandidates(rawW, rawH, scale)
        else -> return null
      }

      var rawScaledBitmap: Bitmap? = null
      for (candidate in candidateSizes) {
        if (candidate.width >= rawW && candidate.height >= rawH) continue
        val attempt = allocZeroedN32Bitmap(candidate.width, candidate.height)
        val decoded = try {
          codec.readPixels(attempt)
          true
        } catch (_: IllegalArgumentException) {
          false
        } catch (_: UnsupportedOperationException) {
          false
        }
        if (decoded) {
          rawScaledBitmap = attempt
          break
        } else {
          attempt.close()
        }
      }

      val decodedBitmap = rawScaledBitmap ?: return null
      try {
        if (
          decodedBitmap.width == targetRawW &&
          decodedBitmap.height == targetRawH &&
          origin == EncodedOrigin.TOP_LEFT
        ) {
          decodedBitmap.setImmutable()
          return Image.makeFromBitmap(decodedBitmap)
        }

        decodedBitmap.setImmutable()
        val tempRawImage = Image.makeFromBitmap(decodedBitmap)
        val dstBitmap = allocZeroedN32Bitmap(targetDisplayW, targetDisplayH)
        val canvas = Canvas(dstBitmap)
        val paint = Paint().apply { blendMode = BlendMode.SRC }
        try {
          if (origin != EncodedOrigin.TOP_LEFT) {
            canvas.concat(origin.toMatrix(targetDisplayW, targetDisplayH))
          }
          canvas.drawImageRect(
            tempRawImage,
            Rect.makeWH(decodedBitmap.width.toFloat(), decodedBitmap.height.toFloat()),
            Rect.makeWH(targetRawW.toFloat(), targetRawH.toFloat()),
            SamplingMode.LINEAR,
            paint,
            true,
          )
        } finally {
          paint.close()
          canvas.close()
          tempRawImage.close()
        }
        dstBitmap.setImmutable()
        return try {
          Image.makeFromBitmap(dstBitmap)
        } finally {
          dstBitmap.close()
        }
      } finally {
        decodedBitmap.close()
      }
    }

    /**
     * 生成 libjpeg IDCT 硬件离散缩放 `k/8` 候选尺寸（优先选取 `>= scale` 的最小档，兼容仅支持 1/8, 1/4, 1/2 的实现）。
     */
    private fun buildJpegScaledCandidates(rawW: Int, rawH: Int, scale: Float): List<IntSize> {
      val preferredNumerators = buildList {
        val bestEighth = (1..7).firstOrNull { it / 8f >= scale } ?: 7
        add(bestEighth)
        val bestPowerOfTwo = listOf(1, 2, 4).firstOrNull { it / 8f >= scale } ?: 4
        if (bestPowerOfTwo != bestEighth) add(bestPowerOfTwo)
        // 若按 ceil 公式在个别奇偶边界差 1px，补充 floor 尺寸兜底
      }
      val result = ArrayList<IntSize>(preferredNumerators.size * 2)
      for (k in preferredNumerators) {
        val ceilW = max(1, (rawW * k + 7) / 8)
        val ceilH = max(1, (rawH * k + 7) / 8)
        result.add(IntSize(ceilW, ceilH))
        val floorW = max(1, (rawW * k) / 8)
        val floorH = max(1, (rawH * k) / 8)
        if (floorW != ceilW || floorH != ceilH) {
          result.add(IntSize(min(rawW, floorW), min(rawH, floorH)))
        }
      }
      return result
    }

    private fun decodeScaledViaDeferredImage(
      bytes: ByteArray,
      targetDisplayW: Int,
      targetDisplayH: Int,
    ): Image {
      val lazyImage = Image.makeFromEncoded(bytes)
      try {
        val dstBitmap = allocZeroedN32Bitmap(targetDisplayW, targetDisplayH)
        try {
          val pixmap = dstBitmap.peekPixels()
          val scaledByPixmap = try {
            pixmap != null && lazyImage.scalePixels(pixmap, SamplingMode.LINEAR, false)
          } finally {
            pixmap?.close()
          }

          if (!scaledByPixmap) {
            val canvas = Canvas(dstBitmap)
            val paint = Paint().apply { blendMode = BlendMode.SRC }
            try {
              canvas.drawImageRect(
                lazyImage,
                Rect.makeWH(lazyImage.width.toFloat(), lazyImage.height.toFloat()),
                Rect.makeWH(targetDisplayW.toFloat(), targetDisplayH.toFloat()),
                SamplingMode.LINEAR,
                paint,
                true,
              )
            } finally {
              paint.close()
              canvas.close()
            }
          }

          dstBitmap.setImmutable()
          return Image.makeFromBitmap(dstBitmap)
        } finally {
          dstBitmap.close()
        }
      } finally {
        lazyImage.close()
      }
    }

    private fun allocZeroedN32Bitmap(width: Int, height: Int): Bitmap {
      val bitmap = Bitmap()
      val info = ImageInfo.makeN32Premul(width, height)
      check(bitmap.allocPixelsFlags(info, true)) {
        "Failed to allocate Skia bitmap pixels: ${width}x${height}"
      }
      return bitmap
    }
  }
}
