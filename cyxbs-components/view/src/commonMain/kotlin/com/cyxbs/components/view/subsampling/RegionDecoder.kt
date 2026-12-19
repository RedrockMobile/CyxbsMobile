package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineDispatcher

/**
 * 跨平台流式区域解码器抽象接口。
 *
 * 约定：
 * 1. [imageSize] 为应用 EXIF 方向矫正后的「正向展示宽高」；
 * 2. [decodeRegion] 的输入 [region] 位于正向展示坐标系下，返回值同样为正向朝向的 [ImageBitmap]；
 * 3. 实现类需支持在受限并发线程池中安全调用 [decodeRegion]，并在所有调用结束后由 [close] 释放底层句柄。
 */
internal interface RegionDecoder {
  val imageSize: IntSize

  suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap?

  /** 退后台或切回缩略底图时释放平台侧可选的层级解码缓存 */
  fun trimMemory() = Unit

  fun close()
}

internal fun interface RegionDecoderFactory {
  suspend fun create(
    source: SubsamplingImageSource,
    config: SubsamplingConfig,
  ): RegionDecoder
}

internal expect val subsamplingDecodeDispatcher: CoroutineDispatcher

internal expect suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder
