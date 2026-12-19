package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.test.runTest
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopRegionDecoderTest {

  @Test
  fun streamsSubsampledRegionsFromLocalFileAccurately() = runTest {
    val tempFile = Files.createTempFile("subsampling_test_", ".png").toFile()
    try {
      // 生成 1024 x 512 测试图：左半纯红，右半纯绿
      val img = BufferedImage(1024, 512, BufferedImage.TYPE_INT_RGB)
      val g = img.createGraphics()
      g.color = Color(220, 20, 30)
      g.fillRect(0, 0, 512, 512)
      g.color = Color(20, 200, 40)
      g.fillRect(512, 0, 512, 512)
      g.dispose()
      ImageIO.write(img, "png", tempFile)

      val decoder = createPlatformRegionDecoder(
        source = SubsamplingImageSource.File(tempFile.absolutePath),
        config = SubsamplingConfig(tileSize = 256, decoderParallelism = 2),
      )
      try {
        assertEquals(IntSize(1024, 512), decoder.imageSize)

        // 读取右半区 512x512 并以 sampleSize = 2 降采样，预期输出 256x256 绿色瓦片
        val rightTile = decoder.decodeRegion(
          region = IntRect(left = 512, top = 0, right = 1024, bottom = 512),
          sampleSize = 2,
        )
        assertNotNull(rightTile)
        assertEquals(256, rightTile.width)
        assertEquals(256, rightTile.height)

        val pixels: PixelMap = rightTile.toPixelMap()
        val centerColor = pixels[128, 128]
        assertTrue(centerColor.green > 0.7f && centerColor.red < 0.2f)
      } finally {
        decoder.close()
      }
    } finally {
      tempFile.delete()
    }
  }

  @Test
  fun supportsBackwardSeekingAcrossOutOfOrderRegionDecodesOnSingleSlot() = runTest {
    val tempFile = Files.createTempFile("subsampling_seek_test_", ".png").toFile()
    try {
      val img = BufferedImage(1024, 512, BufferedImage.TYPE_INT_RGB)
      val g = img.createGraphics()
      g.color = Color(220, 20, 30)
      g.fillRect(0, 0, 512, 512)
      g.color = Color(20, 200, 40)
      g.fillRect(512, 0, 512, 512)
      g.dispose()
      ImageIO.write(img, "png", tempFile)

      // decoderParallelism = 1 强制复用同一个 ReaderSlot，验证先读右半区再回退读左半区
      val decoder = createPlatformRegionDecoder(
        source = SubsamplingImageSource.File(tempFile.absolutePath),
        config = SubsamplingConfig(tileSize = 256, decoderParallelism = 1),
      )
      try {
        val rightTile = decoder.decodeRegion(
          region = IntRect(left = 512, top = 0, right = 1024, bottom = 512),
          sampleSize = 2,
        )
        assertNotNull(rightTile)
        assertTrue(rightTile.toPixelMap()[128, 128].green > 0.7f)

        val leftTile = decoder.decodeRegion(
          region = IntRect(left = 0, top = 0, right = 512, bottom = 512),
          sampleSize = 2,
        )
        assertNotNull(leftTile)
        val leftColor = leftTile.toPixelMap()[128, 128]
        assertTrue(leftColor.red > 0.7f && leftColor.green < 0.2f)
      } finally {
        decoder.close()
      }
    } finally {
      tempFile.delete()
    }
  }
}
