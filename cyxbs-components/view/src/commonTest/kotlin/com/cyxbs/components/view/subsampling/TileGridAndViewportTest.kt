package com.cyxbs.components.view.subsampling

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TileGridAndViewportTest {

  @Test
  fun sampleSizeFollowsPowerOfTwoLadder() {
    val rawSize = IntSize(8000, 4000)
    val baseSize = Size(1000f, 500f)

    // scale=1 -> ratio=8 -> sampleSize=8
    assertEquals(8, TileGridCalculator.calculateSampleSize(rawSize, baseSize, scale = 1f))
    // scale=1.8 -> ratio=4.44 -> sampleSize=4
    assertEquals(4, TileGridCalculator.calculateSampleSize(rawSize, baseSize, scale = 1.8f))
    // scale=3.5 -> ratio=2.28 -> sampleSize=2
    assertEquals(2, TileGridCalculator.calculateSampleSize(rawSize, baseSize, scale = 3.5f))
    // scale=8.0 -> ratio=1.0 -> sampleSize=1
    assertEquals(1, TileGridCalculator.calculateSampleSize(rawSize, baseSize, scale = 8f))
    // 超倍放大最小保持为 1
    assertEquals(1, TileGridCalculator.calculateSampleSize(rawSize, baseSize, scale = 15f))
  }

  @Test
  fun thumbnailSampleSizeKeepsMaxSideWithinBound() {
    assertEquals(
      8,
      TileGridCalculator.calculateThumbnailSampleSize(IntSize(10000, 8000), maxDimension = 1440),
    )
    assertEquals(
      1,
      TileGridCalculator.calculateThumbnailSampleSize(IntSize(1200, 900), maxDimension = 1440),
    )
  }

  @Test
  fun tileGridCoversFullImageWithoutGapsOrOverlaps() {
    val imageSize = IntSize(2500, 1700)
    val grid = TileGridCalculator.buildTileGrid(
      imageSize = imageSize,
      sampleSize = 2,
      tileSize = 512, // step = 1024 -> cols = 3, rows = 2
    )
    assertEquals(6, grid.size)

    val row0 = grid.filter { it.key.row == 0 }.sortedBy { it.key.col }
    assertEquals(3, row0.size)
    assertEquals(0, row0[0].srcRect.left)
    assertEquals(row0[0].srcRect.right, row0[1].srcRect.left)
    assertEquals(row0[1].srcRect.right, row0[2].srcRect.left)
    assertEquals(2500, row0[2].srcRect.right)

    val col0 = grid.filter { it.key.col == 0 }.sortedBy { it.key.row }
    assertEquals(2, col0.size)
    assertEquals(0, col0[0].srcRect.top)
    assertEquals(col0[0].srcRect.bottom, col0[1].srcRect.top)
    assertEquals(1700, col0[1].srcRect.bottom)
  }

  @Test
  fun selectVisibleTilesOrdersCenterFirst() {
    val imageSize = IntSize(4096, 4096)
    val grid = TileGridCalculator.buildTileGrid(imageSize, sampleSize = 1, tileSize = 512) // 8x8
    // 聚焦在 (0.68, 0.68) 附近，即第 5 行第 5 列 (5*512..6*512 => 0.625..0.75)
    val visible = TileGridCalculator.selectVisibleTiles(
      grid = grid,
      visibleNormalizedRect = Rect(0.60f, 0.60f, 0.76f, 0.76f),
      preloadMarginFraction = 0f,
    )
    assertTrue(visible.isNotEmpty())
    assertEquals(TileKey(sampleSize = 1, row = 5, col = 5), visible.first().key)
  }

  @Test
  fun viewportFromCenteredAspectRatioMatchesExpectedNormalizedBounds() {
    val container = IntSize(1000, 2000)
    // 图片宽高比 1:1 -> 基础内容尺寸 1000 x 1000，垂直居中于 2000 高的容器中
    // 放大 2 倍（缩放后 2000 x 2000 刚好铺满容器），向右平移 250px（看到偏左区域）
    val viewport = SubsamplingViewport.fromCenteredAspectRatio(
      containerSize = container,
      imageAspectRatio = 1f,
      scale = 2f,
      offset = Offset(x = 250f, y = 0f),
    )

    // x: (2000 - 1000) / 2 - 250 = 250 -> left = 250 / 2000 = 0.125, right = 1250 / 2000 = 0.625
    // y: 2000 高铺满 2000 容器且 offset.y = 0 -> top = 0, bottom = 1
    assertNear(0.125f, viewport.visibleNormalizedRect.left)
    assertNear(0.625f, viewport.visibleNormalizedRect.right)
    assertNear(0f, viewport.visibleNormalizedRect.top)
    assertNear(1f, viewport.visibleNormalizedRect.bottom)
  }

  @Test
  fun exifOrientationTransformRoundTripsCornersCorrectly() {
    val rawSize = IntSize(4000, 3000)
    // 顺时针旋转 90 度后，展示空间尺寸变为 3000 x 4000
    val displaySize90 = ExifOrientationTransform.rawToDisplaySize(rawSize, 90)
    assertEquals(IntSize(3000, 4000), displaySize90)

    // 展示空间的右上角 500x600 区域 (left=2500..3000, top=0..600)
    // 顺时针转 90° 前，它来自原始未旋转图像的左上角：left=0..600, top=0..500
    val mappedRaw90 = ExifOrientationTransform.displayToRawRect(
      displayRect = IntRect(left = 2500, top = 0, right = 3000, bottom = 600),
      rawSize = rawSize,
      rotationDegrees = 90,
    )
    assertEquals(IntRect(left = 0, top = 0, right = 600, bottom = 500), mappedRaw90)

    // 顺时针旋转 270 度（逆时针 90 度），展示空间的左上角 500x600 来自原图右上角：left=3400..4000, top=0..500
    val mappedRaw270 = ExifOrientationTransform.displayToRawRect(
      displayRect = IntRect(left = 0, top = 0, right = 500, bottom = 600),
      rawSize = rawSize,
      rotationDegrees = 270,
    )
    assertEquals(IntRect(left = 3400, top = 0, right = 4000, bottom = 500), mappedRaw270)
  }

  @Test
  fun jpegExifReaderExtractsOrientationFromLittleAndBigEndianHeaders() {
    // 构造最小合法 JPEG + APP1 Exif 段（Big-Endian "MM", Orientation = 6 -> 90°）
    val bigEndianExif = byteArrayOf(
      0xFF.toByte(), 0xD8.toByte(), // SOI
      0xFF.toByte(), 0xE1.toByte(), // APP1
      0x00, 0x1E,                   // Length = 30 bytes
      'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
      'M'.code.toByte(), 'M'.code.toByte(), 0x00, 0x2A, // TIFF Big-Endian
      0x00, 0x00, 0x00, 0x08,       // IFD0 offset = 8
      0x00, 0x01,                   // 1 directory entry
      0x01, 0x12,                   // Tag = Orientation (0x0112)
      0x00, 0x03,                   // Type = SHORT
      0x00, 0x00, 0x00, 0x01,       // Count = 1
      0x00, 0x06, 0x00, 0x00,       // Value = 6 (Rotate 90 CW)
    )
    assertEquals(90, JpegExifReader.readRotationDegrees(bigEndianExif))

    // Little-Endian "II", Orientation = 8 -> 270°
    val littleEndianExif = byteArrayOf(
      0xFF.toByte(), 0xD8.toByte(),
      0xFF.toByte(), 0xE1.toByte(),
      0x1E, 0x00, // 注意：JPEG 段长度本身永远是 Big-Endian！修正为 0x00, 0x1E
    )
    val validLittleEndianExif = byteArrayOf(
      0xFF.toByte(), 0xD8.toByte(),
      0xFF.toByte(), 0xE1.toByte(),
      0x00, 0x1E,
      'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
      'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00,
      0x08, 0x00, 0x00, 0x00,
      0x01, 0x00,
      0x12, 0x01,
      0x03, 0x00,
      0x01, 0x00, 0x00, 0x00,
      0x08, 0x00, 0x00, 0x00,
    )
    assertEquals(0, JpegExifReader.readRotationDegrees(littleEndianExif))
    assertEquals(270, JpegExifReader.readRotationDegrees(validLittleEndianExif))
  }

  private fun assertNear(expected: Float, actual: Float, epsilon: Float = 1e-4f) {
    assertTrue(
      abs(expected - actual) <= epsilon,
      "Expected $expected, actual $actual",
    )
  }
}
