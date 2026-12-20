package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.Immutable

/**
 * 超大图分片加载的数据源定义。
 *
 * 优先使用 [File] 直接传递本地文件路径，使各平台解码器基于系统文件流/内存映射按需读取，
 * 避免将整张大图编码字节全量读入堆内存。
 */
@Immutable
sealed interface SubsamplingImageSource {
  /** 用于标识数据源身份的稳定键值，仅当 [key] 变化时才重建底层解码器 */
  val key: Any

  /** 本地磁盘文件数据源 */
  @Immutable
  data class File(
    val path: String,
    override val key: Any = path,
  ) : SubsamplingImageSource

  /**
   * 内存编码字节数据源（适用于 Web 端或未落盘字节流）。
   *
   * 按 [key] 判等，避免调用方重复生成内容相同但引用不同的 [ByteArray] 导致解码器反复重建。
   */
  @Immutable
  class Bytes(
    val bytes: ByteArray,
    override val key: Any,
  ) : SubsamplingImageSource {
    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is Bytes) return false
      return key == other.key
    }

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = "SubsamplingImageSource.Bytes(key=$key, size=${bytes.size})"
  }
}
