package com.cyxbs.pages.schoolcar.utils

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.absolutePath
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.div
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.filesDir
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.Sink

actual val imageFile: PlatformFile
  get() = FileKit.filesDir / "schoolcar_map.png"

actual fun getAbsolutePath(): String {
  return imageFile.nsUrl.path.orEmpty()
}

actual fun getSink(): Sink {
  return FileSystem.SYSTEM.sink(getAbsolutePath().toPath())
}

actual fun isFileExist(): Boolean {
  return imageFile.exists()
}

actual suspend fun deleteImageFile() = withContext(Dispatchers.Default) {
  imageFile.delete()
}

actual suspend fun cachedImageSource(): SubsamplingImageSource? = withContext(Dispatchers.Default) {
  return@withContext if (isFileExist()) SubsamplingImageSource.File(getAbsolutePath()) else null
}

actual val dispatchersIO: CoroutineDispatcher
  get() = Dispatchers.Default
