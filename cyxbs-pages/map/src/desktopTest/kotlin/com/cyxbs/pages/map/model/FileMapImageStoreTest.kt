package com.cyxbs.pages.map.model

import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import okio.use
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileMapImageStoreTest {
  private lateinit var tempDir: java.io.File
  private val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
  private val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

  @BeforeTest
  fun setUp() {
    tempDir = Files.createTempDirectory("file-map-store-test").toFile()
  }

  @AfterTest
  fun tearDown() {
    tempDir.deleteRecursively()
  }

  private fun createStore(
    handler: suspend (
      normalizedUrl: String,
      targetFile: okio.Path,
      fileSystem: FileSystem,
      onProgress: (Float) -> Unit,
    ) -> StreamDownloadMeta,
  ): FileMapImageStore {
    return FileMapImageStore(
      fileSystem = FileSystem.SYSTEM,
      filesDirProvider = { tempDir.toOkioPath() },
      downloader = handler,
    )
  }

  private fun writePayload(
    fileSystem: FileSystem,
    targetFile: okio.Path,
    bytes: ByteArray,
    reportedContentLength: Long? = bytes.size.toLong(),
  ): StreamDownloadMeta {
    fileSystem.sink(targetFile).buffer().use { sink ->
      sink.write(bytes)
      sink.flush()
    }
    return StreamDownloadMeta(
      writtenBytes = bytes.size.toLong(),
      contentLength = reportedContentLength,
      headerBytes = bytes.copyOf(minOf(bytes.size, 12)),
      headerLength = minOf(bytes.size, 12),
    )
  }

  @Test
  fun atomicCommitWritesVersionedFileAndManifestAndCleansLegacyFile() = runTest {
    val legacyFile = tempDir.resolve("map_image.jpg")
    legacyFile.writeBytes(jpegHeader + byteArrayOf(1, 2, 3))

    val payload = jpegHeader + ByteArray(64) { 7 }
    val store = createStore { _, target, fs, onProgress ->
      onProgress(0.5f)
      onProgress(1f)
      writePayload(fs, target, payload)
    }

    val progress = mutableListOf<Float>()
    val source = store.downloadAndCache("http://example.com/map.jpg", 10L) { progress += it }

    val fileSource = assertIs<SubsamplingImageSource.File>(source)
    assertTrue(java.io.File(fileSource.path).exists())
    assertFalse(legacyFile.exists(), "Legacy map_image.jpg should be cleaned up without migration")
    assertTrue(tempDir.resolve("map").listFiles()?.none { it.name.endsWith(".tmp") } == true)
    assertTrue(tempDir.resolve("map/manifest.json").exists())
    assertEquals(listOf(0.5f, 1f), progress)

    val cached = store.readCached()
    assertNotNull(cached)
    assertEquals(10L, cached.version)
    assertEquals("https://example.com/map.jpg", cached.url)
    assertEquals(fileSource.path, assertIs<SubsamplingImageSource.File>(cached.source).path)
  }

  @Test
  fun updateFailureOrCancellationPreservesExistingCachedVersion() = runTest {
    val v1Payload = jpegHeader + ByteArray(32) { 1 }
    var shouldCancel = false
    val store = createStore { _, target, fs, _ ->
      if (shouldCancel) {
        fs.sink(target).buffer().use { it.write(byteArrayOf(1, 2, 3)) }
        throw CancellationException("cancelled mid-download")
      }
      writePayload(fs, target, v1Payload)
    }

    store.downloadAndCache("https://example.com/map.jpg", 1L) {}
    val v1File = tempDir.resolve("map/map_v1.img")
    assertTrue(v1File.exists())

    shouldCancel = true
    assertFailsWith<CancellationException> {
      store.downloadAndCache("https://example.com/map.jpg", 2L) {}
    }

    assertTrue(tempDir.resolve("map").listFiles()?.none { it.name.endsWith(".tmp") } == true, "Temp file should be deleted on cancel")
    assertFalse(tempDir.resolve("map/map_v2.img").exists())
    assertTrue(v1File.exists(), "Existing cached v1 must remain intact")
    val cached = store.readCached()
    assertNotNull(cached)
    assertEquals(1L, cached.version)
  }

  @Test
  fun rejectsHtmlOrIncompleteDownloadWithoutOverwritingCache() = runTest {
    val v1Payload = pngHeader + ByteArray(40) { 2 }
    var mode = "valid"
    val store = createStore { _, target, fs, _ ->
      when (mode) {
        "html" -> writePayload(fs, target, "<html>502 Bad Gateway</html>".encodeToByteArray())
        "truncated" -> writePayload(fs, target, pngHeader + ByteArray(10), reportedContentLength = 100L)
        else -> writePayload(fs, target, v1Payload)
      }
    }

    store.downloadAndCache("https://example.com/map.png", 1L) {}

    mode = "html"
    assertFailsWith<IllegalStateException> {
      store.downloadAndCache("https://example.com/map.png", 2L) {}
    }
    mode = "truncated"
    assertFailsWith<IllegalStateException> {
      store.downloadAndCache("https://example.com/map.png", 3L) {}
    }

    val cached = store.readCached()
    assertNotNull(cached)
    assertEquals(1L, cached.version)
    assertTrue(tempDir.resolve("map").listFiles()?.none { it.name.endsWith(".tmp") } == true)
  }

  @Test
  fun corruptedLocalFileIsRejectedAndCleanedOnRead() = runTest {
    val store = createStore { _, target, fs, _ ->
      writePayload(fs, target, jpegHeader + ByteArray(20) { 3 })
    }
    store.downloadAndCache("https://example.com/map.jpg", 5L) {}

    // 模拟磁盘文件被截断损坏
    tempDir.resolve("map/map_v5.img").writeBytes(byteArrayOf(0x01, 0x02))

    assertNull(store.readCached())
    assertFalse(tempDir.resolve("map/manifest.json").exists())
  }

  @Test
  fun newerCommitDeletesSupersededVersionFiles() = runTest {
    val store = createStore { _, target, fs, _ ->
      writePayload(fs, target, jpegHeader + ByteArray(24) { 9 })
    }
    store.downloadAndCache("https://example.com/map.jpg", 1L) {}
    assertTrue(tempDir.resolve("map/map_v1.img").exists())

    store.downloadAndCache("https://example.com/map.jpg", 2L) {}
    assertFalse(tempDir.resolve("map/map_v1.img").exists())
    assertTrue(tempDir.resolve("map/map_v2.img").exists())
  }
}
