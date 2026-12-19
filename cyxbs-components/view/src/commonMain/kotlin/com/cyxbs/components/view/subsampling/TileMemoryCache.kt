package com.cyxbs.components.view.subsampling

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig

/**
 * 按字节容量上限淘汰的瓦片内存 LRU 缓存。
 *
 * 仅在主状态协调协程内访问；淘汰时优先跳过 [protectedKeys]（当前正在展示的活跃瓦片）。
 */
internal class TileMemoryCache(
  private val maxSizeBytes: Int,
) {
  private class Entry(
    val bitmap: ImageBitmap,
    val byteCount: Int,
  )

  // Kotlin LinkedHashMap 在 commonMain 中按插入顺序维护，通过 remove + put 实现跨平台一致的 LRU 访问序
  private val map = LinkedHashMap<TileKey, Entry>()

  var currentSizeBytes: Int = 0
    private set

  val size: Int
    get() = map.size

  fun get(key: TileKey): ImageBitmap? {
    val existing = map.remove(key) ?: return null
    map[key] = existing
    return existing.bitmap
  }

  fun put(
    key: TileKey,
    bitmap: ImageBitmap,
    protectedKeys: Set<TileKey> = emptySet(),
  ) {
    if (maxSizeBytes <= 0) return
    val bytes = estimateBitmapBytes(bitmap)
    if (bytes > maxSizeBytes && protectedKeys.isEmpty()) return

    map.remove(key)?.let { old ->
      currentSizeBytes -= old.byteCount
    }
    map[key] = Entry(bitmap = bitmap, byteCount = bytes)
    currentSizeBytes += bytes

    trimToSize(protectedKeys)
  }

  fun clear() {
    map.clear()
    currentSizeBytes = 0
  }

  private fun trimToSize(protectedKeys: Set<TileKey>) {
    if (currentSizeBytes <= maxSizeBytes) return

    // 第一轮：优先淘汰非当前屏幕保护的旧瓦片
    val iterator = map.entries.iterator()
    while (currentSizeBytes > maxSizeBytes && iterator.hasNext()) {
      val entry = iterator.next()
      if (entry.key !in protectedKeys) {
        currentSizeBytes -= entry.value.byteCount
        iterator.remove()
      }
    }

    // 第二轮：若受保护瓦片总大小本身已超出预算，按严格 LRU 兜底淘汰（跳过刚写入的最新元素）
    if (currentSizeBytes > maxSizeBytes && map.size > 1) {
      val strictIterator = map.entries.iterator()
      while (currentSizeBytes > maxSizeBytes && map.size > 1 && strictIterator.hasNext()) {
        val entry = strictIterator.next()
        currentSizeBytes -= entry.value.byteCount
        strictIterator.remove()
      }
    }
  }

  companion object {
    fun estimateBitmapBytes(bitmap: ImageBitmap): Int {
      val bytesPerPixel = when (bitmap.config) {
        ImageBitmapConfig.Rgb565 -> 2
        ImageBitmapConfig.Alpha8 -> 1
        ImageBitmapConfig.F16 -> 8
        else -> 4
      }
      val total = bitmap.width.toLong() * bitmap.height.toLong() * bytesPerPixel.toLong()
      return total.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }
  }
}
