package com.cyxbs.pages.schoolcar.utils

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CoroutineDispatcher
import okio.Sink

actual val imageFile: PlatformFile
	get() = TODO("Not yet implemented")

actual fun getAbsolutePath(): String {
	return ""
}

actual fun getSink(): Sink {
	TODO("Not yet implemented")
}

actual fun isFileExist(): Boolean {
	TODO("Not yet implemented")
}

actual suspend fun deleteImageFile() {
}

actual suspend fun cachedImageSource(): SubsamplingImageSource? {
	// Web 端没有本地文件系统，暂不支持本地地图图片
	return null
}

actual val dispatchersIO: CoroutineDispatcher
	get() = TODO("Not yet implemented")