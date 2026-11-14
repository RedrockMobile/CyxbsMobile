package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import com.cyxbs.pages.map.util.MapImageDownloadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class MapImageLoaderTest {
  private fun cachedFileSource(version: Long) =
    SubsamplingImageSource.File(path = "/cache/map_image.jpg", key = version)

  @Test
  fun cachedFileWithMatchingVersionReturnsCachedSourceWithoutDownloading() = runTest {
    var downloadCount = 0
    val loader = MapImageLoader(
      readCachedSource = { version -> cachedFileSource(version) },
      readCachedVersion = { 7L },
      downloadImage = { _, _ ->
        downloadCount++
        error("download should not run")
      },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 7L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    val source = assertIs<SubsamplingImageSource.File>(success.source)
    assertEquals("/cache/map_image.jpg", source.path)
    assertEquals(7L, source.key)
    assertEquals(false, success.updateAvailable)
    assertEquals(0, downloadCount)
  }

  @Test
  fun cachedFileWithDifferentVersionSignalsUpdate() = runTest {
    var downloadCount = 0
    val loader = MapImageLoader(
      readCachedSource = { version -> cachedFileSource(version) },
      readCachedVersion = { 7L },
      downloadImage = { _, _ ->
        downloadCount++
        error("download should not run")
      },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 8L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertEquals(7L, success.source.key)
    assertEquals(true, success.updateAvailable)
    assertEquals(0, downloadCount)
  }

  @Test
  fun missingCachedFileDownloadsAndReturnsFileSource() = runTest {
    val downloadedBytes = byteArrayOf(7, 8, 9)
    val progress = mutableListOf<Float>()
    var downloadStarted = 0
    var savedVersion: Long? = null
    var cacheWritten = false
    val loader = MapImageLoader(
      readCachedSource = { version -> if (cacheWritten) cachedFileSource(version) else null },
      readCachedVersion = { 2L },
      downloadImage = { _, listener ->
        listener(50L, 200L)
        cacheWritten = true
        MapImageDownloadResult(downloadedBytes, isCached = true)
      },
      saveVersion = { savedVersion = it },
    )

    val result = loader.load(
      request = MapImageLoadRequest("https://example.com/map.png", 3L, false),
      onDownloadStart = { downloadStarted++ },
      onProgress = { progress += it },
    )

    val success = assertIs<MapImageLoadResult.Success>(result)
    val source = assertIs<SubsamplingImageSource.File>(success.source)
    assertEquals(3L, source.key)
    assertEquals(false, success.updateAvailable)
    assertEquals(1, downloadStarted)
    assertEquals(listOf(0.25f), progress)
    assertEquals(3L, savedVersion)
  }

  @Test
  fun downloadedImageFallsBackToBytesWhenCacheUnavailable() = runTest {
    val downloadedBytes = byteArrayOf(4, 5, 6)
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, _ -> MapImageDownloadResult(downloadedBytes, isCached = false) },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    val source = assertIs<SubsamplingImageSource.Bytes>(success.source)
    assertContentEquals(downloadedBytes, source.bytes)
    assertEquals(3L, source.key)
    assertEquals(false, success.updateAvailable)
  }

  @Test
  fun zeroContentLengthReportsZeroProgress() = runTest {
    val progress = mutableListOf<Float>()
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, listener ->
        listener(0L, 0L)
        MapImageDownloadResult(byteArrayOf(2), isCached = false)
      },
    )

    loader.load(
      request = MapImageLoadRequest("https://example.com/map.png", 3L, false),
      onDownloadStart = {},
      onProgress = { progress += it },
    )

    assertEquals(listOf(0f), progress)
  }

  @Test
  fun missingCachedVersionDownloadsEvenWhenFileExists() = runTest {
    var downloadCount = 0
    val loader = MapImageLoader(
      readCachedSource = { version -> cachedFileSource(version) },
      readCachedVersion = { null },
      downloadImage = { _, _ ->
        downloadCount++
        MapImageDownloadResult(byteArrayOf(2), isCached = false)
      },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertIs<SubsamplingImageSource.Bytes>(success.source)
    assertEquals(1, downloadCount)
  }

  @Test
  fun forceDownloadIgnoresAvailableCache() = runTest {
    var downloadCount = 0
    var cacheWritten = false
    val loader = MapImageLoader(
      readCachedSource = { version -> if (cacheWritten) cachedFileSource(version) else cachedFileSource(3L) },
      readCachedVersion = { 3L },
      downloadImage = { _, _ ->
        downloadCount++
        cacheWritten = true
        MapImageDownloadResult(byteArrayOf(2), isCached = true)
      },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, true), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertIs<SubsamplingImageSource.File>(success.source)
    assertEquals(1, downloadCount)
  }

  @Test
  fun downloadedImageWithoutCacheDoesNotSaveVersion() = runTest {
    var savedVersion: Long? = null
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, _ -> MapImageDownloadResult(byteArrayOf(2), isCached = false) },
      saveVersion = { savedVersion = it },
    )

    loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})

    assertNull(savedVersion)
  }

  @Test
  fun downloadExceptionReturnsFailure() = runTest {
    val cause = IllegalStateException("network unavailable")
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, _ -> throw cause },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})

    val failure = assertIs<MapImageLoadResult.Failure>(result)
    assertEquals(cause, failure.cause)
  }

  @Test
  fun downloadCancellationIsRethrown() = runTest {
    val cancellation = CancellationException("cancelled")
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, _ -> throw cancellation },
    )

    val thrown = assertFailsWith<CancellationException> {
      loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})
    }

    assertEquals(cancellation, thrown)
  }

  @Test
  fun saveVersionExceptionStillReturnsDownloadedSource() = runTest {
    var cacheWritten = false
    val loader = MapImageLoader(
      readCachedSource = { version -> if (cacheWritten) cachedFileSource(version) else null },
      readCachedVersion = { null },
      downloadImage = { _, _ ->
        cacheWritten = true
        MapImageDownloadResult(byteArrayOf(4, 5, 6), isCached = true)
      },
      saveVersion = { throw IllegalStateException("settings unavailable") },
    )

    val result = loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertIs<SubsamplingImageSource.File>(success.source)
    assertEquals(false, success.updateAvailable)
  }

  @Test
  fun saveVersionCancellationIsRethrown() = runTest {
    val cancellation = CancellationException("cancelled")
    val loader = MapImageLoader(
      readCachedSource = { null },
      readCachedVersion = { null },
      downloadImage = { _, _ -> MapImageDownloadResult(byteArrayOf(2), isCached = true) },
      saveVersion = { throw cancellation },
    )

    val thrown = assertFailsWith<CancellationException> {
      loader.load(MapImageLoadRequest("https://example.com/map.png", 3L, false), {}, {})
    }

    assertEquals(cancellation, thrown)
  }
}
