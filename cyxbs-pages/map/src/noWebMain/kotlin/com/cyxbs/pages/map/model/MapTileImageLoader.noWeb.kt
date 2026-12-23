package com.cyxbs.pages.map.model

import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.filesDir
import io.github.vinceglb.filekit.path
import okio.Path
import okio.Path.Companion.toPath

internal actual fun mapTileCacheDirectory(): Path = FileKit.filesDir.path.toPath()
