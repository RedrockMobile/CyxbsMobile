package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapImageLoaderTest {

  private class FakeMapImageStore(
    var cached: CachedMapImage? = null,
    var onDownload: suspend (url: String, version: Long, onProgress: (Float) -> Unit) -> SubsamplingImageSource =
      { url, version, _ -> SubsamplingImageSource.File("/cache/map_v$version.img", key = mapImageSourceKey(version, url)) },
  ) : MapImageStore {
    var downloadCalls = 0
    var invalidateCalls = 0

    override suspend fun readCached(): CachedMapImage? = cached

    override suspend fun downloadAndCache(
      url: String,
      version: Long,
      onProgress: (Float) -> Unit,
    ): SubsamplingImageSource {
      downloadCalls++
      val result = onDownload(url, version, onProgress)
      cached = CachedMapImage(source = result, version = version, url = url)
      return result
    }

    override suspend fun invalidate() {
      invalidateCalls++
      cached = null
    }
  }

  @Test
  fun cachedImageWithMatchingVersionAndUrlReturnsWithoutDownloading() = runTest {
    val cachedSource = SubsamplingImageSource.File("/cache/map_v7.img", key = "7|https://example.com/map.jpg")
    val store = FakeMapImageStore(
      cached = CachedMapImage(cachedSource, version = 7L, url = "https://example.com/map.jpg"),
    )
    val loader = MapImageLoader(store)

    val result = loader.load(MapImageLoadRequest("http://example.com/map.jpg", 7L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertEquals(cachedSource, success.source)
    assertFalse(success.updateAvailable)
    assertEquals(0, store.downloadCalls)
  }

  @Test
  fun cachedImageWithDifferentVersionSignalsUpdateAvailable() = runTest {
    val cachedSource = SubsamplingImageSource.File("/cache/map_v7.img", key = "7|https://example.com/map.jpg")
    val store = FakeMapImageStore(
      cached = CachedMapImage(cachedSource, version = 7L, url = "https://example.com/map.jpg"),
    )
    val loader = MapImageLoader(store)

    val result = loader.load(MapImageLoadRequest("https://example.com/map.jpg", 8L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertEquals(cachedSource, success.source)
    assertTrue(success.updateAvailable)
    assertEquals(0, store.downloadCalls)
  }

  @Test
  fun cachedImageWithDifferentUrlTriggersDownloadEvenIfVersionMatches() = runTest {
    val oldSource = SubsamplingImageSource.File("/cache/map_v7.img", key = "7|https://cdn1.example.com/map.jpg")
    val store = FakeMapImageStore(
      cached = CachedMapImage(oldSource, version = 7L, url = "https://cdn1.example.com/map.jpg"),
    )
    val loader = MapImageLoader(store)

    val result = loader.load(MapImageLoadRequest("https://cdn2.example.com/map.jpg", 7L, false), {}, {})

    val success = assertIs<MapImageLoadResult.Success>(result)
    assertEquals("7|https://cdn2.example.com/map.jpg", success.source.key)
    assertFalse(success.updateAvailable)
    assertEquals(1, store.downloadCalls)
  }

  @Test
  fun forceDownloadFailurePreservesOldFallbackSource() = runTest {
    val oldSource = SubsamplingImageSource.File("/cache/map_v7.img", key = "7|https://example.com/map.jpg")
    val cause = IllegalStateException("network timeout")
    val store = FakeMapImageStore(
      cached = CachedMapImage(oldSource, version = 7L, url = "https://example.com/map.jpg"),
      onDownload = { _, _, _ -> throw cause },
    )
    val loader = MapImageLoader(store)

    val result = loader.load(MapImageLoadRequest("https://example.com/map.jpg", 8L, forceDownload = true), {}, {})

    val failure = assertIs<MapImageLoadResult.Failure>(result)
    assertEquals(cause, failure.cause)
    assertEquals(oldSource, failure.fallbackSource)
  }

  @Test
  fun firstLoadFailureHasNullFallbackSource() = runTest {
    val cause = IllegalStateException("offline")
    val store = FakeMapImageStore(
      cached = null,
      onDownload = { _, _, _ -> throw cause },
    )
    val loader = MapImageLoader(store)

    val result = loader.load(MapImageLoadRequest("https://example.com/map.jpg", 1L, false), {}, {})

    val failure = assertIs<MapImageLoadResult.Failure>(result)
    assertEquals(cause, failure.cause)
    assertNull(failure.fallbackSource)
  }

  @Test
  fun downloadCancellationIsRethrown() = runTest {
    val cancellation = CancellationException("user dismissed progress")
    val store = FakeMapImageStore(
      onDownload = { _, _, _ -> throw cancellation },
    )
    val loader = MapImageLoader(store)

    val thrown = assertFailsWith<CancellationException> {
      loader.load(MapImageLoadRequest("https://example.com/map.jpg", 1L, false), {}, {})
    }
    assertEquals(cancellation, thrown)
  }

  @Test
  fun invalidateDelegatesToStore() = runTest {
    val store = FakeMapImageStore(
      cached = CachedMapImage(SubsamplingImageSource.File("/cache/map_v1.img"), 1L, "https://example.com/map.jpg"),
    )
    val loader = MapImageLoader(store)

    loader.invalidateCache()

    assertEquals(1, store.invalidateCalls)
    assertNull(store.cached)
  }

  @Test
  fun supportedImageHeaderAcceptsValidFormatsAndRejectsHtmlOrTruncated() {
    assertTrue(isSupportedImageHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
    assertTrue(isSupportedImageHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
    assertTrue(
      isSupportedImageHeader(
        byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 0, 0, 0, 0, 'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte())
      )
    )
    assertFalse(isSupportedImageHeader("<!DOCTYPE html>".encodeToByteArray()))
    assertFalse(isSupportedImageHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
  }
}
