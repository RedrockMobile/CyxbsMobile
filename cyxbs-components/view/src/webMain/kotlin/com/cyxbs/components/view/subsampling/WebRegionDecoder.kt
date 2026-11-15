package com.cyxbs.components.view.subsampling

/**
 * Web (JS / WasmJs) 平台降采样安全兜底解码器入口。
 *
 * 浏览器沙盒无原生区域文件解码器，委托 [SkiaRegionDecoder] 将超大图受控缩放至不超过
 * [SKIA_MAX_BACKING_DIMENSION] 的后备位图：对 JPEG/WebP 直接走 Skia `Codec` 硬件降采样，
 * 对 PNG 等无硬件缩放格式走惰性 `Image.scalePixels(..., cache = false)` 消除二次全图拷贝与全局缓存驻留。
 */
internal actual suspend fun createPlatformRegionDecoder(
  source: SubsamplingImageSource,
  config: SubsamplingConfig,
): RegionDecoder = SkiaRegionDecoder.create(source)
