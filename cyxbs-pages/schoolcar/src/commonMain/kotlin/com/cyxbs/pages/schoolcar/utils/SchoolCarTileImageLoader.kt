package com.cyxbs.pages.schoolcar.utils

import com.cyxbs.components.utils.extensions.log
import com.cyxbs.components.utils.network.HttpClientNoToken
import io.github.tilestream.TileStreamLogger
import io.github.tilestream.loader.TileImageStore
import io.github.tilestream.loader.createTileImageStore
import okio.Path

internal expect fun schoolCarTileCacheDirectory(): Path

internal fun createSchoolCarTileImageStore(): TileImageStore = createTileImageStore(
  httpClient = HttpClientNoToken,
  cacheDirectory = ::schoolCarTileCacheDirectory,
  namespace = "schoolcar",
  upgradeHttpToHttps = true,
  legacyFilesToClean = listOf("schoolcar_map.jpg"),
  logger = TileStreamLogger { tag, msg -> log(tag, msg) },
)
