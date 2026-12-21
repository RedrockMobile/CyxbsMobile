package com.cyxbs.pages.map.model

import com.cyxbs.components.utils.extensions.log
import com.cyxbs.components.utils.network.HttpClientNoToken
import io.github.tilestream.TileStreamLogger
import io.github.tilestream.loader.TileImageLoader
import io.github.tilestream.loader.createTileImageStore
import okio.Path

internal expect fun mapTileCacheDirectory(): Path

internal fun createMapTileImageLoader(): TileImageLoader = TileImageLoader(
  store = createTileImageStore(
    httpClient = HttpClientNoToken,
    cacheDirectory = ::mapTileCacheDirectory,
    namespace = "map",
    upgradeHttpToHttps = true,
    legacyFilesToClean = listOf("map_image.jpg"),
    logger = TileStreamLogger { tag, msg -> log(tag, msg) },
  ),
  upgradeHttpToHttps = true,
)
