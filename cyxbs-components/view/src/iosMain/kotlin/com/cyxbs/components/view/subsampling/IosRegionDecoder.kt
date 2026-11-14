@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.channels.Channel
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFNumberRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextRotateCTM
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGInterpolationLow
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceSubsampleFactor
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.max

internal actual suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder = IosRegionDecoder.create(source, config)

private class IosRegionDecoder private constructor(
  override val imageSize: IntSize,
  private val rawSize: IntSize,
  private val rotationDegrees: Int,
  private val sources: List<CGImageSourceRef>,
) : RegionDecoder {

  private val sourcePool = Channel<CGImageSourceRef>(capacity = sources.size).apply {
    for (src in sources) {
      trySend(src)
    }
  }
  private val closed = AtomicBoolean(false)

  override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap? {
    if (closed.load()) return null
    if (region.width <= 0 || region.height <= 0) return null

    val imgSource = sourcePool.receiveCatching().getOrNull() ?: return null
    try {
      if (closed.load()) return null
      val isFullImage =
        region.left == 0 &&
          region.top == 0 &&
          region.width == imageSize.width &&
          region.height == imageSize.height

      // 全图降采样（如首帧常驻底图）直接走 Apple Media Engine 硬件加速 Thumbnail 管线
      if (isFullImage && sampleSize > 1) {
        decodeHardwareThumbnail(imgSource, sampleSize)?.let { return it }
      }

      return decodeCroppedTile(imgSource, region, sampleSize)
    } finally {
      if (!closed.load()) {
        sourcePool.trySend(imgSource)
      }
    }
  }

  private fun decodeHardwareThumbnail(
    imgSource: CGImageSourceRef,
    sampleSize: Int,
  ): ImageBitmap? = memScoped {
    val step = sampleSize.coerceAtLeast(1)
    val maxOutSide = max(
      ceil(imageSize.width.toDouble() / step).toInt(),
      ceil(imageSize.height.toDouble() / step).toInt(),
    ).coerceAtLeast(1)

    val maxPixelSizeVal = alloc<IntVar>().apply { value = maxOutSide }
    val maxPixelNum = CFNumberCreate(kCFAllocatorDefault, kCFNumberSInt32Type, maxPixelSizeVal.ptr)
      ?: return null
    val options = createMutableDict(4) ?: run {
      CFRelease(maxPixelNum)
      return null
    }
    try {
      CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
      CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
      CFDictionarySetValue(options, kCGImageSourceShouldCache, kCFBooleanFalse)
      CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, maxPixelNum)

      val thumbnailCg = CGImageSourceCreateThumbnailAtIndex(imgSource, 0u, options) ?: return null
      try {
        val outW = CGImageGetWidth(thumbnailCg).toInt().coerceAtLeast(1)
        val outH = CGImageGetHeight(thumbnailCg).toInt().coerceAtLeast(1)
        // kCGImageSourceCreateThumbnailWithTransform 已在硬件解码阶段完成旋转矫正
        return rasterizeCgImageToBitmap(
          cgImage = thumbnailCg,
          outW = outW,
          outH = outH,
          rotationDegrees = 0,
        )
      } finally {
        CGImageRelease(thumbnailCg)
      }
    } finally {
      CFRelease(options)
      CFRelease(maxPixelNum)
    }
  }

  private fun decodeCroppedTile(
    imgSource: CGImageSourceRef,
    displayRegion: IntRect,
    sampleSize: Int,
  ): ImageBitmap? = memScoped {
    val rawRect = ExifOrientationTransform.displayToRawRect(
      displayRect = displayRegion,
      rawSize = rawSize,
      rotationDegrees = rotationDegrees,
    )
    if (rawRect.width <= 0 || rawRect.height <= 0) return null

    val step = sampleSize.coerceAtLeast(1)
    val hardwareSubsample = when {
      step >= 8 -> 8
      step >= 4 -> 4
      step >= 2 -> 2
      else -> 1
    }

    var subsampleNum: CFNumberRef? = null
    val options = createMutableDict(2) ?: return null
    try {
      // 显式关闭 ImageIO 全图像素缓存，防止超大地图全量驻留内存
      CFDictionarySetValue(options, kCGImageSourceShouldCache, kCFBooleanFalse)
      if (hardwareSubsample > 1) {
        val factorVar = alloc<IntVar>().apply { value = hardwareSubsample }
        subsampleNum = CFNumberCreate(kCFAllocatorDefault, kCFNumberSInt32Type, factorVar.ptr)
        if (subsampleNum != null) {
          CFDictionarySetValue(options, kCGImageSourceSubsampleFactor, subsampleNum)
        }
      }

      val fullCg = CGImageSourceCreateImageAtIndex(imgSource, 0u, options) ?: return null
      try {
        val cgW = CGImageGetWidth(fullCg).toDouble()
        val cgH = CGImageGetHeight(fullCg).toDouble()
        if (cgW <= 0.0 || cgH <= 0.0) return null

        // 若系统应用了硬件子采样，fullCg 尺寸已按比例缩小，按实际宽高比自适应映射裁剪矩形
        val scaleX = cgW / rawSize.width.toDouble()
        val scaleY = cgH / rawSize.height.toDouble()
        val cropRect = CGRectMake(
          x = rawRect.left.toDouble() * scaleX,
          y = rawRect.top.toDouble() * scaleY,
          width = (rawRect.width.toDouble() * scaleX).coerceAtLeast(1.0),
          height = (rawRect.height.toDouble() * scaleY).coerceAtLeast(1.0),
        )

        val croppedCg = CGImageCreateWithImageInRect(fullCg, cropRect) ?: return null
        try {
          val outW = ceil(displayRegion.width.toDouble() / step).toInt().coerceAtLeast(1)
          val outH = ceil(displayRegion.height.toDouble() / step).toInt().coerceAtLeast(1)
          return rasterizeCgImageToBitmap(
            cgImage = croppedCg,
            outW = outW,
            outH = outH,
            rotationDegrees = rotationDegrees,
          )
        } finally {
          CGImageRelease(croppedCg)
        }
      } finally {
        CGImageRelease(fullCg)
      }
    } finally {
      CFRelease(options)
      if (subsampleNum != null) {
        CFRelease(subsampleNum)
      }
    }
  }

  override fun close() {
    if (!closed.compareAndSet(expectedValue = false, newValue = true)) return
    sourcePool.close()
    for (src in sources) {
      CFRelease(src)
    }
  }

  companion object {
    fun create(
      source: SubsamplingImageSource,
      config: SubsamplingConfig,
    ): IosRegionDecoder {
      val poolCount = when (source) {
        is SubsamplingImageSource.File -> config.decoderParallelism.coerceIn(1, 3)
        // Bytes 模式下为避免复制多份编码内存，使用单实例（或小体积共享）
        is SubsamplingImageSource.Bytes -> 1
      }
      val created = ArrayList<CGImageSourceRef>(poolCount)
      try {
        repeat(poolCount) {
          created.add(openImageSource(source))
        }
        val (rawSize, rotationDegrees) = readDimensionsAndRotation(created.first())
        val displaySize = ExifOrientationTransform.rawToDisplaySize(rawSize, rotationDegrees)
        return IosRegionDecoder(
          imageSize = displaySize,
          rawSize = rawSize,
          rotationDegrees = rotationDegrees,
          sources = created,
        )
      } catch (t: Throwable) {
        for (src in created) {
          CFRelease(src)
        }
        throw t
      }
    }

    private fun openImageSource(source: SubsamplingImageSource): CGImageSourceRef {
      val noCacheOptions = createMutableDict(1)
      try {
        if (noCacheOptions != null) {
          CFDictionarySetValue(noCacheOptions, kCGImageSourceShouldCache, kCFBooleanFalse)
        }
        return when (source) {
          is SubsamplingImageSource.File -> {
            require(NSFileManager.defaultManager.fileExistsAtPath(source.path)) {
              "Image file does not exist on iOS filesystem"
            }
            val nsUrl = NSURL.fileURLWithPath(source.path)
            val cfUrl = CFBridgingRetain(nsUrl)?.reinterpret<kotlinx.cinterop.CPointed>() as? CFURLRef
              ?: throw IllegalStateException("Failed to bridge NSURL to CFURLRef")
            try {
              CGImageSourceCreateWithURL(cfUrl, noCacheOptions)
                ?: throw IllegalStateException("CGImageSourceCreateWithURL returned null")
            } finally {
              CFRelease(cfUrl)
            }
          }
          is SubsamplingImageSource.Bytes -> {
            require(source.bytes.isNotEmpty()) { "Empty image byte array" }
            val cfData = source.bytes.usePinned { pinned ->
              CFDataCreate(
                kCFAllocatorDefault,
                pinned.addressOf(0).reinterpret(),
                source.bytes.size.convert(),
              )
            } ?: throw IllegalStateException("CFDataCreate returned null")
            try {
              CGImageSourceCreateWithData(cfData, noCacheOptions)
                ?: throw IllegalStateException("CGImageSourceCreateWithData returned null")
            } finally {
              CFRelease(cfData)
            }
          }
        }
      } finally {
        if (noCacheOptions != null) {
          CFRelease(noCacheOptions)
        }
      }
    }

    private fun readDimensionsAndRotation(imgSource: CGImageSourceRef): Pair<IntSize, Int> = memScoped {
      val noCacheOptions = createMutableDict(1)
      if (noCacheOptions != null) {
        CFDictionarySetValue(noCacheOptions, kCGImageSourceShouldCache, kCFBooleanFalse)
      }
      val props: CFDictionaryRef = try {
        CGImageSourceCopyPropertiesAtIndex(imgSource, 0u, noCacheOptions)
          ?: throw IllegalStateException("CGImageSourceCopyPropertiesAtIndex returned null")
      } finally {
        if (noCacheOptions != null) {
          CFRelease(noCacheOptions)
        }
      }

      try {
        val width = readDictInt(props, kCGImagePropertyPixelWidth) ?: 0
        val height = readDictInt(props, kCGImagePropertyPixelHeight) ?: 0
        require(width > 0 && height > 0) { "Invalid iOS image dimensions: ${width}x${height}" }
        val orientation = readDictInt(props, kCGImagePropertyOrientation) ?: 1
        val degrees = JpegExifReader.exifOrientationToDegrees(orientation)
        return IntSize(width, height) to degrees
      } finally {
        CFRelease(props)
      }
    }

    private fun readDictInt(dict: CFDictionaryRef, key: kotlinx.cinterop.COpaquePointer?): Int? = memScoped {
      if (key == null) return null
      val rawVal = CFDictionaryGetValue(dict, key) ?: return null
      val outVar = alloc<IntVar>()
      val ok = CFNumberGetValue(rawVal.reinterpret(), kCFNumberSInt32Type, outVar.ptr)
      return if (ok) outVar.value else null
    }

    private fun createMutableDict(capacity: Int) = CFDictionaryCreateMutable(
      kCFAllocatorDefault,
      capacity.convert(),
      kCFTypeDictionaryKeyCallBacks.ptr,
      kCFTypeDictionaryValueCallBacks.ptr,
    )

    private fun rasterizeCgImageToBitmap(
      cgImage: CGImageRef,
      outW: Int,
      outH: Int,
      rotationDegrees: Int,
    ): ImageBitmap? {
      val normalized = ExifOrientationTransform.normalizeRotation(rotationDegrees)
      val rowBytes = outW * 4
      val pixelBytes = ByteArray(rowBytes * outH)

      val drawn = pixelBytes.usePinned { pinned ->
        val colorSpace = CGColorSpaceCreateDeviceRGB() ?: return@usePinned false
        try {
          val bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
          val context = CGBitmapContextCreate(
            data = pinned.addressOf(0),
            width = outW.convert(),
            height = outH.convert(),
            bitsPerComponent = 8u,
            bytesPerRow = rowBytes.convert(),
            space = colorSpace,
            bitmapInfo = bitmapInfo,
          ) ?: return@usePinned false
          try {
            CGContextSetInterpolationQuality(context, kCGInterpolationLow)
            val drawW: Double
            val drawH: Double
            // CoreGraphics 原点位于左下角（+Y 向上），视觉顺时针旋转 90° 对应数学旋转 -PI/2
            when (normalized) {
              90 -> {
                CGContextTranslateCTM(context, 0.0, outH.toDouble())
                CGContextRotateCTM(context, -PI / 2.0)
                drawW = outH.toDouble()
                drawH = outW.toDouble()
              }
              180 -> {
                CGContextTranslateCTM(context, outW.toDouble(), outH.toDouble())
                CGContextRotateCTM(context, -PI)
                drawW = outW.toDouble()
                drawH = outH.toDouble()
              }
              270 -> {
                CGContextTranslateCTM(context, outW.toDouble(), 0.0)
                CGContextRotateCTM(context, PI / 2.0)
                drawW = outH.toDouble()
                drawH = outW.toDouble()
              }
              else -> {
                drawW = outW.toDouble()
                drawH = outH.toDouble()
              }
            }
            CGContextDrawImage(context, CGRectMake(0.0, 0.0, drawW, drawH), cgImage)
            true
          } finally {
            CGContextRelease(context)
          }
        } finally {
          CGColorSpaceRelease(colorSpace)
        }
      }
      if (!drawn) return null

      val skiaBitmap = Bitmap()
      val imageInfo = ImageInfo(outW, outH, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
      val installed = skiaBitmap.installPixels(imageInfo, pixelBytes, rowBytes)
      if (!installed) {
        skiaBitmap.close()
        return null
      }
      skiaBitmap.setImmutable()
      return skiaBitmap.asComposeImageBitmap()
    }
  }
}
