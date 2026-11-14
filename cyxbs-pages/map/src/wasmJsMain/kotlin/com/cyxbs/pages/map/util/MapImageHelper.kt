package com.cyxbs.pages.map.util

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okio.Sink

actual val imageFile: PlatformFile
  get() = TODO("Not yet implemented")

actual fun getAbsolutePath(): String {
  return ""
}

actual fun getSink(append: Boolean): Sink {
  TODO("Not yet implemented")
}

actual fun isFileExist(): Boolean {
  // Web 端没有本地文件系统，地图图片只存在于内存中
  return false
}

actual suspend fun deleteImageFile() {

}

actual suspend fun cachedImageSource(version: Long): SubsamplingImageSource? {
  return null
}

actual val dispatchersIO: CoroutineDispatcher
  get() = Dispatchers.Default
