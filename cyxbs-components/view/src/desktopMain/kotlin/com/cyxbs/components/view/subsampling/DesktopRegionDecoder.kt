package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.channels.Channel
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.stream.FileImageInputStream
import javax.imageio.stream.ImageInputStream
import javax.imageio.stream.MemoryCacheImageInputStream

internal actual suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder = DesktopRegionDecoder.create(source, config)

private class DesktopRegionDecoder private constructor(
  override val imageSize: IntSize,
  private val rawSize: IntSize,
  private val rotationDegrees: Int,
  private val slots: List<ReaderSlot>,
) : RegionDecoder {

  private class ReaderSlot(
    val stream: ImageInputStream,
    val reader: ImageReader,
  ) {
    fun close() {
      try {
        reader.dispose()
      } catch (_: Throwable) {
      }
      try {
        stream.close()
      } catch (_: Throwable) {
      }
    }
  }

  private val slotPool = Channel<ReaderSlot>(capacity = slots.size).apply {
    for (slot in slots) {
      trySend(slot)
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

    val slot = slotPool.receiveCatching().getOrNull() ?: return null
    val bufferedImage: BufferedImage? = try {
      if (closed.get()) {
        null
      } else {
        val step = sampleSize.coerceAtLeast(1)
        val param = slot.reader.defaultReadParam.apply {
          sourceRegion = Rectangle(rawRect.left, rawRect.top, rawRect.width, rawRect.height)
          setSourceSubsampling(step, step, 0, 0)
        }
        slot.reader.read(0, param)
      }
    } finally {
      if (!closed.get()) {
        slotPool.trySend(slot)
      }
    }

    val decoded = bufferedImage ?: return null
    val oriented = if (rotationDegrees != 0) {
      rotateBufferedImage(decoded, rotationDegrees)
    } else {
      decoded
    }
    return oriented.toComposeImageBitmap()
  }

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    slotPool.close()
    for (slot in slots) {
      slot.close()
    }
  }

  companion object {
    fun create(
      source: SubsamplingImageSource,
      config: SubsamplingConfig,
    ): DesktopRegionDecoder {
      val rotationDegrees = readRotation(source)
      val poolCount = config.decoderParallelism.coerceIn(1, 4)
      val createdSlots = ArrayList<ReaderSlot>(poolCount)
      try {
        repeat(poolCount) {
          createdSlots.add(openReaderSlot(source))
        }
        val firstReader = createdSlots.first().reader
        val rawSize = IntSize(firstReader.getWidth(0), firstReader.getHeight(0))
        val displaySize = ExifOrientationTransform.rawToDisplaySize(rawSize, rotationDegrees)
        return DesktopRegionDecoder(
          imageSize = displaySize,
          rawSize = rawSize,
          rotationDegrees = rotationDegrees,
          slots = createdSlots,
        )
      } catch (t: Throwable) {
        for (slot in createdSlots) {
          slot.close()
        }
        throw t
      }
    }

    private fun openReaderSlot(source: SubsamplingImageSource): ReaderSlot {
      val stream: ImageInputStream = when (source) {
        is SubsamplingImageSource.File -> {
          val file = File(source.path)
          require(file.isFile && file.exists()) { "Image file does not exist: name=${file.name}" }
          FileImageInputStream(file)
        }
        is SubsamplingImageSource.Bytes -> {
          MemoryCacheImageInputStream(ByteArrayInputStream(source.bytes))
        }
      }
      try {
        val readers = ImageIO.getImageReaders(stream)
        require(readers.hasNext()) { "No ImageIO reader found for image source" }
        val reader = readers.next()
        // 允许在同一池化 reader 上乱序向后/向前随机读取瓦片
        reader.setInput(stream, false, true)
        return ReaderSlot(stream = stream, reader = reader)
      } catch (t: Throwable) {
        try {
          stream.close()
        } catch (_: Throwable) {
        }
        throw t
      }
    }

    private fun readRotation(source: SubsamplingImageSource): Int {
      return try {
        when (source) {
          is SubsamplingImageSource.File -> {
            RandomAccessFile(source.path, "r").use { raf ->
              val headerLen = minOf(raf.length(), 65536L).toInt()
              if (headerLen <= 4) return 0
              val header = ByteArray(headerLen)
              raf.readFully(header)
              JpegExifReader.readRotationDegrees(header, headerLen)
            }
          }
          is SubsamplingImageSource.Bytes -> {
            JpegExifReader.readRotationDegrees(source.bytes)
          }
        }
      } catch (_: Throwable) {
        0
      }
    }

    private fun rotateBufferedImage(src: BufferedImage, degrees: Int): BufferedImage {
      val normalized = ExifOrientationTransform.normalizeRotation(degrees)
      if (normalized == 0) return src
      val outW = if (normalized == 90 || normalized == 270) src.height else src.width
      val outH = if (normalized == 90 || normalized == 270) src.width else src.height
      val type = if (src.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
      val dst = BufferedImage(outW, outH, type)
      val g2d = dst.createGraphics()
      try {
        when (normalized) {
          90 -> {
            g2d.translate(outW.toDouble(), 0.0)
            g2d.rotate(Math.toRadians(90.0))
          }
          180 -> {
            g2d.translate(outW.toDouble(), outH.toDouble())
            g2d.rotate(Math.toRadians(180.0))
          }
          270 -> {
            g2d.translate(0.0, outH.toDouble())
            g2d.rotate(Math.toRadians(270.0))
          }
        }
        g2d.drawImage(src, 0, 0, null)
      } finally {
        g2d.dispose()
      }
      return dst
    }
  }
}
