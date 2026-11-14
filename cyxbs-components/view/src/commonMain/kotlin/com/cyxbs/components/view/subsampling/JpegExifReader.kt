package com.cyxbs.components.view.subsampling

/**
 * 轻量纯 Kotlin JPEG EXIF 方向解析器（解析 APP1 段 TIFF Tag `0x0112`）。
 *
 * 用于无系统 Exif API 的平台（Desktop / Web）或内存字节流快速提取正交旋转角度（0 / 90 / 180 / 270）。
 * 仅扫描文件头部元数据段，遇到 SOS 图像压缩流立即停止，耗时微秒级且零像素分配。
 */
internal object JpegExifReader {

  fun readRotationDegrees(bytes: ByteArray, length: Int = bytes.size): Int {
    val limit = length.coerceAtMost(bytes.size)
    if (limit < 4 || readUInt16BE(bytes, 0) != 0xFFD8) return 0

    var offset = 2
    while (offset + 4 <= limit) {
      if ((bytes[offset].toInt() and 0xFF) != 0xFF) return 0
      var marker = bytes[offset + 1].toInt() and 0xFF
      while (marker == 0xFF && offset + 2 < limit) {
        offset++
        marker = bytes[offset + 1].toInt() and 0xFF
      }
      // SOS (0xDA) 或 EOI (0xD9) 说明元数据区已结束
      if (marker == 0xDA || marker == 0xD9) return 0
      if (marker == 0x00 || (marker in 0xD0..0xD8) || marker == 0x01) {
        offset += 2
        continue
      }

      if (offset + 4 > limit) return 0
      val segmentLength = readUInt16BE(bytes, offset + 2)
      if (segmentLength < 2 || offset + 2 + segmentLength > limit) return 0

      // APP1 (0xE1) + "Exif\0\0"
      if (marker == 0xE1 && segmentLength >= 14) {
        val headerStart = offset + 4
        if (
          bytes[headerStart] == 'E'.code.toByte() &&
          bytes[headerStart + 1] == 'x'.code.toByte() &&
          bytes[headerStart + 2] == 'i'.code.toByte() &&
          bytes[headerStart + 3] == 'f'.code.toByte() &&
          bytes[headerStart + 4] == 0.toByte() &&
          bytes[headerStart + 5] == 0.toByte()
        ) {
          val tiffStart = headerStart + 6
          val tiffLength = segmentLength - 8
          return parseTiffOrientation(bytes, tiffStart, tiffLength)
        }
      }

      offset += 2 + segmentLength
    }
    return 0
  }

  fun exifOrientationToDegrees(orientation: Int): Int = when (orientation) {
    3, 4 -> 180
    6, 5 -> 90
    8, 7 -> 270
    else -> 0
  }

  private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, tiffLength: Int): Int {
    if (tiffLength < 8 || tiffStart + tiffLength > bytes.size) return 0
    val byteOrder = readUInt16BE(bytes, tiffStart)
    val littleEndian = when (byteOrder) {
      0x4949 -> true  // "II"
      0x4D4D -> false // "MM"
      else -> return 0
    }
    if (readUInt16(bytes, tiffStart + 2, littleEndian) != 0x002A) return 0
    val ifdOffset = readInt32(bytes, tiffStart + 4, littleEndian)
    if (ifdOffset < 8 || ifdOffset + 2 > tiffLength) return 0

    val dirStart = tiffStart + ifdOffset
    val entryCount = readUInt16(bytes, dirStart, littleEndian)
    for (i in 0 until entryCount) {
      val entryOffset = dirStart + 2 + i * 12
      if (entryOffset + 12 > tiffStart + tiffLength) break
      val tag = readUInt16(bytes, entryOffset, littleEndian)
      if (tag == 0x0112) {
        val orientation = readUInt16(bytes, entryOffset + 8, littleEndian)
        return exifOrientationToDegrees(orientation)
      }
    }
    return 0
  }

  private fun readUInt16BE(bytes: ByteArray, offset: Int): Int {
    return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
  }

  private fun readUInt16(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    return if (littleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
  }

  private fun readInt32(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    val b2 = bytes[offset + 2].toInt() and 0xFF
    val b3 = bytes[offset + 3].toInt() and 0xFF
    return if (littleEndian) {
      (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
    } else {
      (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }
  }
}
