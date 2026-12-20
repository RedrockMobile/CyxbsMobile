package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Graphics
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkiaRegionDecoderTest {

  @Test
  fun downsamplesOversizedJpegWithoutPollutingGlobalResourceCache() = runTest {
    // 2048 x 1024 超上限测试图（上限设为 512）：左半红，右半绿
    val jpegBytes = encodeTwoHalfImage(
      width = 2048,
      height = 1024,
      format = "jpg",
      imageType = BufferedImage.TYPE_INT_RGB,
      leftColor = Color(220, 20, 30),
      rightColor = Color(20, 200, 40),
    )

    Graphics.purgeResourceCache()
    val cacheBefore = Graphics.resourceCacheTotalUsed

    val decoder = SkiaRegionDecoder.create(
      source = SubsamplingImageSource.Bytes(jpegBytes, key = "oversized_jpeg"),
      maxBackingDimension = 512,
    )
    try {
      assertEquals(IntSize(2048, 1024), decoder.imageSize)
      assertEquals(0, Graphics.resourceCacheTotalUsed - cacheBefore)

      val leftTile = decoder.decodeRegion(IntRect(0, 0, 1024, 1024), sampleSize = 4)
      assertNotNull(leftTile)
      assertEquals(256, leftTile.width)
      assertEquals(256, leftTile.height)
      val leftCenter = leftTile.toPixelMap()[128, 128]
      assertTrue(leftCenter.red > 0.7f && leftCenter.green < 0.2f)

      val rightTile = decoder.decodeRegion(IntRect(1024, 0, 2048, 1024), sampleSize = 4)
      assertNotNull(rightTile)
      val rightCenter = rightTile.toPixelMap()[128, 128]
      assertTrue(rightCenter.green > 0.65f && rightCenter.red < 0.2f)
    } finally {
      decoder.close()
    }
  }

  @Test
  fun downsamplesOversizedTransparentPngWithoutGlobalCacheRetention() = runTest {
    // 2048 x 1024 带透明通道 PNG（上限设为 512）：左半全透明，右半不透明蓝
    val pngBytes = encodeTwoHalfImage(
      width = 2048,
      height = 1024,
      format = "png",
      imageType = BufferedImage.TYPE_INT_ARGB,
      leftColor = Color(0, 0, 0, 0),
      rightColor = Color(25, 60, 230, 255),
    )

    Graphics.purgeResourceCache()
    val cacheBefore = Graphics.resourceCacheTotalUsed

    val decoder = SkiaRegionDecoder.create(
      source = SubsamplingImageSource.Bytes(pngBytes, key = "oversized_png"),
      maxBackingDimension = 512,
    )
    try {
      assertEquals(IntSize(2048, 1024), decoder.imageSize)
      assertEquals(0, Graphics.resourceCacheTotalUsed - cacheBefore)

      val transparentTile = decoder.decodeRegion(IntRect(0, 0, 1024, 1024), sampleSize = 4)
      assertNotNull(transparentTile)
      val transparentCenter = transparentTile.toPixelMap()[128, 128]
      assertTrue(transparentCenter.alpha < 0.05f)

      val blueTile = decoder.decodeRegion(IntRect(1024, 0, 2048, 1024), sampleSize = 4)
      assertNotNull(blueTile)
      val blueCenter = blueTile.toPixelMap()[128, 128]
      assertTrue(blueCenter.blue > 0.7f && blueCenter.alpha > 0.95f)
    } finally {
      decoder.close()
    }
  }

  @Test
  fun appliesExifOrientationForBothDownsampledAndDirectPaths() = runTest {
    // 编码尺寸 1200 x 600（左红右绿），写入 EXIF Orientation = 6 (RIGHT_TOP, 顺时针 90°)
    // 旋转后展示尺寸应为 600 x 1200，上半红、下半绿
    val rawJpeg = encodeTwoHalfImage(
      width = 1200,
      height = 600,
      format = "jpg",
      imageType = BufferedImage.TYPE_INT_RGB,
      leftColor = Color(220, 20, 30),
      rightColor = Color(20, 200, 40),
    )
    val rotatedJpeg = injectExifOrientation(rawJpeg, orientation = 6)

    for (maxDim in listOf(400, 4096)) {
      val decoder = SkiaRegionDecoder.create(
        source = SubsamplingImageSource.Bytes(rotatedJpeg, key = "exif_$maxDim"),
        maxBackingDimension = maxDim,
      )
      try {
        assertEquals(IntSize(600, 1200), decoder.imageSize)

        val topHalf = decoder.decodeRegion(IntRect(0, 0, 600, 600), sampleSize = 2)
        assertNotNull(topHalf)
        val topColor = topHalf.toPixelMap()[150, 150]
        assertTrue(topColor.red > 0.7f && topColor.green < 0.2f, "maxDim=$maxDim top=$topColor")

        val bottomHalf = decoder.decodeRegion(IntRect(0, 600, 600, 1200), sampleSize = 2)
        assertNotNull(bottomHalf)
        val bottomColor = bottomHalf.toPixelMap()[150, 150]
        assertTrue(bottomColor.green > 0.65f && bottomColor.red < 0.2f, "maxDim=$maxDim bottom=$bottomColor")
      } finally {
        decoder.close()
      }
    }
  }

  @Test
  fun handlesLifecycleClampingAndRejectsFileSource() = runTest {
    assertFailsWith<UnsupportedOperationException> {
      SkiaRegionDecoder.create(SubsamplingImageSource.File("/not/supported.png"))
    }

    val pngBytes = encodeTwoHalfImage(
      width = 256,
      height = 128,
      format = "png",
      imageType = BufferedImage.TYPE_INT_RGB,
      leftColor = Color(220, 20, 30),
      rightColor = Color(20, 200, 40),
    )
    val decoder = SkiaRegionDecoder.create(SubsamplingImageSource.Bytes(pngBytes, key = "small"))
    // 越界区域应裁剪至有效交集 (128..256, 0..128)
    val clampedTile = decoder.decodeRegion(IntRect(128, -50, 400, 200), sampleSize = 1)
    assertNotNull(clampedTile)
    assertEquals(128, clampedTile.width)
    assertEquals(128, clampedTile.height)

    // 完全在图像外的区域返回 null
    assertNull(decoder.decodeRegion(IntRect(300, 0, 400, 100), sampleSize = 1))

    decoder.close()
    decoder.close()
    assertNull(decoder.decodeRegion(IntRect(0, 0, 64, 64), sampleSize = 1))
  }

  private fun encodeTwoHalfImage(
    width: Int,
    height: Int,
    format: String,
    imageType: Int,
    leftColor: Color,
    rightColor: Color,
  ): ByteArray {
    val img = BufferedImage(width, height, imageType)
    val g = img.createGraphics()
    g.background = Color(0, 0, 0, 0)
    g.clearRect(0, 0, width, height)
    g.color = leftColor
    g.fillRect(0, 0, width / 2, height)
    g.color = rightColor
    g.fillRect(width / 2, 0, width - width / 2, height)
    g.dispose()
    val out = ByteArrayOutputStream()
    check(ImageIO.write(img, format, out)) { "Failed to encode $format" }
    return out.toByteArray()
  }

  private fun injectExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
    require(jpeg.size >= 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
    val app1 = byteArrayOf(
      0xFF.toByte(), 0xE1.toByte(),
      0x00, 0x22, // APP1 length = 34
      'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
      'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00, // Little-endian TIFF header
      0x01, 0x00, // 1 IFD entry
      0x12, 0x01, // Tag 0x0112 = Orientation
      0x03, 0x00, // Type 3 = USHORT
      0x01, 0x00, 0x00, 0x00, // Count = 1
      orientation.toByte(), 0x00, 0x00, 0x00, // Value
      0x00, 0x00, 0x00, 0x00, // Next IFD = 0
    )
    val out = ByteArray(2 + app1.size + (jpeg.size - 2))
    out[0] = jpeg[0]
    out[1] = jpeg[1]
    app1.copyInto(out, destinationOffset = 2)
    jpeg.copyInto(out, destinationOffset = 2 + app1.size, startIndex = 2)
    return out
  }
}
