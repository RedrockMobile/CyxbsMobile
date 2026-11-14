package com.cyxbs.components.view.subsampling

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.channels.Channel
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

internal actual suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder = AndroidRegionDecoder.create(source, config)

private class AndroidRegionDecoder private constructor(
  override val imageSize: IntSize,
  private val rawSize: IntSize,
  private val rotationDegrees: Int,
  private val preferRgb565: Boolean,
  private val allDecoders: List<BitmapRegionDecoder>,
) : RegionDecoder {

  private val decoderPool = Channel<BitmapRegionDecoder>(capacity = allDecoders.size).apply {
    for (decoder in allDecoders) {
      trySend(decoder)
    }
  }
  private val closed = AtomicBoolean(false)

  override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap? {
    if (closed.get()) return null
    val rawRect = ExifOrientationTransform.displayToRawRect(
      displayRect = region,
      rawSize = rawSize,
      rotationDegrees = rotationDegrees,
    )
    if (rawRect.width <= 0 || rawRect.height <= 0) return null

    val decoder = decoderPool.receiveCatching().getOrNull() ?: return null
    val decodedBitmap: Bitmap? = try {
      if (closed.get() || decoder.isRecycled) {
        null
      } else {
        val options = BitmapFactory.Options().apply {
          inSampleSize = sampleSize.coerceAtLeast(1)
          inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        decoder.decodeRegion(
          Rect(rawRect.left, rawRect.top, rawRect.right, rawRect.bottom),
          options,
        )
      }
    } finally {
      if (!closed.get()) {
        decoderPool.trySend(decoder)
      }
    }

    val bitmap = decodedBitmap ?: return null
    val oriented = if (rotationDegrees != 0) {
      val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
      val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
      if (rotated !== bitmap) {
        bitmap.recycle()
      }
      rotated
    } else {
      bitmap
    }
    return oriented.asImageBitmap()
  }

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    decoderPool.close()
    for (decoder in allDecoders) {
      if (!decoder.isRecycled) {
        decoder.recycle()
      }
    }
  }

  companion object {
    fun create(
      source: SubsamplingImageSource,
      config: SubsamplingConfig,
    ): AndroidRegionDecoder {
      val rotationDegrees = readExifRotation(source)
      val poolCount = config.decoderParallelism.coerceIn(1, 4)
      val decoders = ArrayList<BitmapRegionDecoder>(poolCount)
      try {
        repeat(poolCount) {
          decoders.add(newNativeDecoder(source))
        }
        val first = decoders.first()
        val rawSize = IntSize(first.width, first.height)
        val displaySize = ExifOrientationTransform.rawToDisplaySize(rawSize, rotationDegrees)
        return AndroidRegionDecoder(
          imageSize = displaySize,
          rawSize = rawSize,
          rotationDegrees = rotationDegrees,
          preferRgb565 = config.preferRgb565,
          allDecoders = decoders,
        )
      } catch (t: Throwable) {
        for (decoder in decoders) {
          if (!decoder.isRecycled) decoder.recycle()
        }
        throw t
      }
    }

    private fun newNativeDecoder(source: SubsamplingImageSource): BitmapRegionDecoder {
      return when (source) {
        is SubsamplingImageSource.File -> {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(source.path)
          } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(source.path, false)
          }
        }
        is SubsamplingImageSource.Bytes -> {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(source.bytes, 0, source.bytes.size)
          } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(source.bytes, 0, source.bytes.size, false)
          }
        }
      } ?: throw IllegalStateException("BitmapRegionDecoder returned null for ${source::class.simpleName}")
    }

    private fun readExifRotation(source: SubsamplingImageSource): Int {
      return try {
        val exif = when (source) {
          is SubsamplingImageSource.File -> ExifInterface(source.path)
          is SubsamplingImageSource.Bytes -> ByteArrayInputStream(source.bytes).use { ExifInterface(it) }
        }
        val orientation = exif.getAttributeInt(
          ExifInterface.TAG_ORIENTATION,
          ExifInterface.ORIENTATION_NORMAL,
        )
        JpegExifReader.exifOrientationToDegrees(orientation)
      } catch (_: Throwable) {
        0
      }
    }
  }
}
