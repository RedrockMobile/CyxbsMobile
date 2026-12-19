package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.Immutable

/**
 * 分片解码与缓存配置。
 *
 * @param tileSize 单块瓦片解码后的基准像素跨度（默认 512px，兼顾单次 IO 延迟与 GPU 纹理上传开销）
 * @param preferRgb565 是否优先采用 RGB_565（适用于 JPG 地图等无透明通道大图，Android 端可降低 50% 瓦片内存）
 * @param preloadMarginFraction 视口四周预加载边距占当前可见视口跨度的比例（默认 0.2f，提升拖动顺滑度）
 * @param maxMemoryCacheBytes 瓦片内存 LRU 缓存容量上限（默认 24MB）
 * @param decoderParallelism 后台并发解码槽位数（默认 3）
 * @param thumbnailMaxDimension 常驻缩略底图的最长边像素上限（默认 1440px）
 */
@Immutable
data class SubsamplingConfig(
  val tileSize: Int = 512,
  val preferRgb565: Boolean = false,
  val preloadMarginFraction: Float = 0.2f,
  val maxMemoryCacheBytes: Int = 24 * 1024 * 1024,
  val decoderParallelism: Int = 3,
  val thumbnailMaxDimension: Int = 1440,
) {
  init {
    require(tileSize >= 64) { "tileSize must be >= 64, actual=$tileSize" }
    require(preloadMarginFraction >= 0f) { "preloadMarginFraction must be >= 0f" }
    require(maxMemoryCacheBytes >= 0) { "maxMemoryCacheBytes must be >= 0" }
    require(decoderParallelism >= 1) { "decoderParallelism must be >= 1" }
    require(thumbnailMaxDimension >= 128) { "thumbnailMaxDimension must be >= 128" }
  }

  companion object {
    val Default = SubsamplingConfig()
  }
}
