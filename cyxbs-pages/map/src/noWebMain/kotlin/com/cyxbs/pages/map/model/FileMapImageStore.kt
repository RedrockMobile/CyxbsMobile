package com.cyxbs.pages.map.model

import com.cyxbs.components.config.serializable.defaultJson
import com.cyxbs.components.utils.network.HttpClientNoToken
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.filesDir
import io.github.vinceglb.filekit.path
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import kotlin.math.min

private const val MAP_DIR_NAME = "map"
private const val MANIFEST_FILE_NAME = "manifest.json"
private const val MANIFEST_TMP_NAME = "manifest.json.tmp"
private const val LEGACY_IMAGE_FILE_NAME = "map_image.jpg"
private const val STREAM_BUFFER_SIZE = 32 * 1024
private const val HEADER_PEEK_SIZE = 12

internal actual fun createPlatformMapImageStore(): MapImageStore = FileMapImageStore()

@Serializable
internal data class MapImageManifest(
  val version: Long,
  val url: String,
  val fileName: String,
  val byteSize: Long,
)

internal data class StreamDownloadMeta(
  val writtenBytes: Long,
  val contentLength: Long?,
  val headerBytes: ByteArray,
  val headerLength: Int,
)

/**
 * 非 Web 端（Android / iOS / Desktop）统一的地图底图磁盘存储实现。
 *
 * - 使用 Ktor `prepareGet().execute { bodyAsChannel() }` 流式写入 `.tmp`，全程不分配整图 `ByteArray`；
 * - 校验字节数与图片魔数头部后原子提交至 `map_v{version}.img` 与 `manifest.json`；
 * - 任何下载或校验失败仅清理 `.tmp`，绝不破坏已有的旧版本可用缓存；
 * - 不迁移老版本根目录 `map_image.jpg`，首次访问时自动清理遗留孤儿文件。
 */
internal class FileMapImageStore(
  private val fileSystem: FileSystem = FileSystem.SYSTEM,
  private val filesDirProvider: () -> Path = { FileKit.filesDir.path.toPath() },
  private val downloader: suspend (
    normalizedUrl: String,
    targetFile: Path,
    fileSystem: FileSystem,
    onProgress: (Float) -> Unit,
  ) -> StreamDownloadMeta = ::defaultStreamDownloadToFile,
) : MapImageStore {

  private val mutex = Mutex()
  private var legacyCleaned = false
  private var tempSequence = 0L

  private val mapDir: Path
    get() = filesDirProvider() / MAP_DIR_NAME

  private val manifestFile: Path
    get() = mapDir / MANIFEST_FILE_NAME

  private val manifestTmpFile: Path
    get() = mapDir / MANIFEST_TMP_NAME

  override suspend fun readCached(): CachedMapImage? = withContext(Dispatchers.IO) {
    mutex.withLock {
      cleanupLegacyFileOnce()
      val manifest = readManifestLocked() ?: run {
        if (fileSystem.exists(manifestFile)) {
          clearAllLocked()
        }
        return@withLock null
      }
      val imagePath = mapDir / manifest.fileName
      if (!isValidCachedImageLocked(imagePath, manifest.byteSize)) {
        clearAllLocked()
        return@withLock null
      }
      CachedMapImage(
        source = SubsamplingImageSource.File(
          path = imagePath.toString(),
          key = mapImageSourceKey(manifest.version, manifest.url),
        ),
        version = manifest.version,
        url = manifest.url,
      )
    }
  }

  override suspend fun downloadAndCache(
    url: String,
    version: Long,
    onProgress: (Float) -> Unit,
  ): SubsamplingImageSource = withContext(Dispatchers.IO) {
    val normalizedUrl = normalizeMapImageUrl(url)
    val dir = mapDir
    val targetName = "map_v$version.img"
    val targetFile = dir / targetName

    val tmpFile = mutex.withLock {
      cleanupLegacyFileOnce()
      fileSystem.createDirectories(dir)
      val seq = ++tempSequence
      val candidate = dir / "map_v${version}_$seq.tmp"
      deleteQuietly(candidate)
      candidate
    }

    try {
      val meta = downloader(normalizedUrl, tmpFile, fileSystem, onProgress)
      validateDownloadedFile(meta)

      mutex.withLock {
        fileSystem.createDirectories(dir)
        atomicReplace(tmpFile, targetFile)
        val manifest = MapImageManifest(
          version = version,
          url = normalizedUrl,
          fileName = targetName,
          byteSize = meta.writtenBytes,
        )
        writeManifestLocked(manifest)
        cleanupOtherFilesLocked(keepFileName = targetName)
      }

      SubsamplingImageSource.File(
        path = targetFile.toString(),
        key = mapImageSourceKey(version, normalizedUrl),
      )
    } catch (ce: CancellationException) {
      deleteQuietly(tmpFile)
      throw ce
    } catch (t: Throwable) {
      deleteQuietly(tmpFile)
      throw t
    }
  }

  override suspend fun invalidate() = withContext(Dispatchers.IO) {
    mutex.withLock {
      cleanupLegacyFileOnce()
      clearAllLocked()
    }
  }

  private fun readManifestLocked(): MapImageManifest? {
    if (!fileSystem.exists(manifestFile)) return null
    return runCatching {
      val json = fileSystem.read(manifestFile) { readUtf8() }
      defaultJson.decodeFromString<MapImageManifest>(json)
    }.getOrNull()
  }

  private fun writeManifestLocked(manifest: MapImageManifest) {
    val json = defaultJson.encodeToString(manifest)
    try {
      fileSystem.write(manifestTmpFile) { writeUtf8(json) }
      atomicReplace(manifestTmpFile, manifestFile)
    } finally {
      deleteQuietly(manifestTmpFile)
    }
  }

  private fun isValidCachedImageLocked(imagePath: Path, expectedSize: Long): Boolean {
    if (expectedSize <= 0L || !fileSystem.exists(imagePath)) return false
    val metadata = runCatching { fileSystem.metadataOrNull(imagePath) }.getOrNull() ?: return false
    if (!metadata.isRegularFile || metadata.size != expectedSize) return false
    val header = ByteArray(HEADER_PEEK_SIZE)
    val readCount = runCatching {
      fileSystem.source(imagePath).buffer().use { source ->
        var total = 0
        while (total < HEADER_PEEK_SIZE) {
          val n = source.read(header, total, HEADER_PEEK_SIZE - total)
          if (n <= 0) break
          total += n
        }
        total
      }
    }.getOrDefault(0)
    return isSupportedImageHeader(header, readCount)
  }

  private fun validateDownloadedFile(meta: StreamDownloadMeta) {
    check(meta.writtenBytes > 0L) { "Map image is empty" }
    val expected = meta.contentLength
    if (expected != null && expected > 0L && meta.writtenBytes != expected) {
      error("Incomplete map image download: expected=$expected, actual=${meta.writtenBytes}")
    }
    check(isSupportedImageHeader(meta.headerBytes, meta.headerLength)) {
      "Downloaded map content is not a supported image format"
    }
  }

  private fun atomicReplace(src: Path, dst: Path) {
    try {
      fileSystem.atomicMove(src, dst)
    } catch (e: IOException) {
      if (fileSystem.exists(dst)) {
        deleteQuietly(dst)
        fileSystem.atomicMove(src, dst)
      } else {
        throw e
      }
    }
  }

  private fun cleanupOtherFilesLocked(keepFileName: String) {
    val entries = runCatching { fileSystem.list(mapDir) }.getOrNull() ?: return
    for (entry in entries) {
      val name = entry.name
      if (name != keepFileName && name != MANIFEST_FILE_NAME) {
        deleteQuietly(entry)
      }
    }
  }

  private fun clearAllLocked() {
    deleteQuietly(manifestFile)
    deleteQuietly(manifestTmpFile)
    val entries = runCatching { fileSystem.list(mapDir) }.getOrNull() ?: return
    for (entry in entries) {
      deleteQuietly(entry)
    }
  }

  private fun cleanupLegacyFileOnce() {
    if (legacyCleaned) return
    legacyCleaned = true
    deleteQuietly(filesDirProvider() / LEGACY_IMAGE_FILE_NAME)
  }

  private fun deleteQuietly(path: Path) {
    runCatching { fileSystem.delete(path, mustExist = false) }
  }
}

private suspend fun defaultStreamDownloadToFile(
  normalizedUrl: String,
  targetFile: Path,
  fileSystem: FileSystem,
  onProgress: (Float) -> Unit,
): StreamDownloadMeta {
  return HttpClientNoToken.prepareMapImageStatement(normalizedUrl, onProgress).execute { response ->
    check(response.status.isSuccess()) {
      "Map image download failed with HTTP ${response.status.value}: ${response.status.description}"
    }
    val contentLength = response.contentLength()
    val channel = response.bodyAsChannel()
    val buffer = ByteArray(STREAM_BUFFER_SIZE)
    val headerBytes = ByteArray(HEADER_PEEK_SIZE)
    var headerLen = 0
    var writtenBytes = 0L

    fileSystem.sink(targetFile).buffer().use { sink ->
      while (!channel.isClosedForRead) {
        val bytesRead = channel.readAvailable(buffer)
        if (bytesRead < 0) break
        if (bytesRead == 0) continue

        if (headerLen < HEADER_PEEK_SIZE) {
          val copyCount = min(bytesRead, HEADER_PEEK_SIZE - headerLen)
          buffer.copyInto(headerBytes, destinationOffset = headerLen, startIndex = 0, endIndex = copyCount)
          headerLen += copyCount
        }
        sink.write(buffer, 0, bytesRead)
        writtenBytes += bytesRead
      }
      sink.flush()
    }

    StreamDownloadMeta(
      writtenBytes = writtenBytes,
      contentLength = contentLength,
      headerBytes = headerBytes,
      headerLength = headerLen,
    )
  }
}
