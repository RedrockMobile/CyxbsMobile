package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SubsamplingStateAndCacheTest {

  @Test
  fun lruCacheEvictsUnprotectedOldestEntriesFirst() {
    // 单张 10x10 ARGB_8888 占 400 bytes；预算 1000 bytes 最多容纳 2 张
    val cache = TileMemoryCache(maxSizeBytes = 1000)
    val k1 = TileKey(1, 0, 0)
    val k2 = TileKey(1, 0, 1)
    val k3 = TileKey(1, 0, 2)

    cache.put(k1, fakeImageBitmap(10, 10))
    cache.put(k2, fakeImageBitmap(10, 10))
    // 访问 k1 使其晋升为最新使用
    assertNotNull(cache.get(k1))

    // 写入 k3，应淘汰最久未使用的 k2，保留 k1 与 k3
    cache.put(k3, fakeImageBitmap(10, 10))
    assertNull(cache.get(k2))
    assertNotNull(cache.get(k1))
    assertNotNull(cache.get(k3))
  }

  @Test
  fun backgroundTilesPreventBlurFlashDuringZoomAndClearOnceCovered() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val imageSize = IntSize(4096, 4096)
    val gateSample1 = CompletableDeferred<Unit>()
    var decodeCalls = 0
    var closedCount = 0

    val fakeDecoder = object : RegionDecoder {
      override val imageSize: IntSize = imageSize
      override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap {
        decodeCalls++
        if (sampleSize == 1) {
          gateSample1.await()
        }
        return fakeImageBitmap(16, 16)
      }

      override fun close() {
        closedCount++
      }
    }

    // 初始全身浏览：scale=1 -> 4096 / 1024 = sampleSize 4（thumbnailMaxDimension=1024 -> thumbnailSampleSize=4）
    var currentViewport by mutableStateOf(
      SubsamplingViewport(
        scale = 1f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 1f, 1f),
      )
    )

    val state = SubsamplingState(
      source = SubsamplingImageSource.File("/mock/map.jpg"),
      config = SubsamplingConfig(
        tileSize = 512,
        preloadMarginFraction = 0f,
        thumbnailMaxDimension = 1024,
      ),
      viewportProvider = { currentViewport },
      decoderFactory = { _, _ -> fakeDecoder },
      decodeDispatcher = dispatcher,
    )

    val job = launch(dispatcher) { state.run() }
    advanceUntilIdle()

    val ready = assertIs<SubsamplingLoadState.Ready>(state.loadState)
    assertEquals(imageSize, ready.imageSize)
    assertNotNull(state.renderSnapshot.thumbnail)
    // 全身浏览态仅解码 1 次底图，不加载多余瓦片
    assertEquals(1, decodeCalls)
    assertTrue(state.renderSnapshot.foregroundTiles.isEmpty())

    // 第一步放大到 scale=2 -> sampleSize=2，聚焦左上角单块区域
    Snapshot.withMutableSnapshot {
      currentViewport = SubsamplingViewport(
        scale = 2f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 0.2f, 0.2f),
      )
    }
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.isNotEmpty())
    assertTrue(state.renderSnapshot.foregroundTiles.all { it.key.sampleSize == 2 })

    // 第二步继续放大到 scale=4 -> sampleSize=1，且卡住 sampleSize=1 的解码模拟耗时 IO
    Snapshot.withMutableSnapshot {
      currentViewport = SubsamplingViewport(
        scale = 4f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 0.1f, 0.1f),
      )
    }
    advanceUntilIdle()

    // 新层级尚未解码完成期间，旧 sampleSize=2 的瓦片必须保留在 backgroundTiles 垫底防闪糊
    assertTrue(state.renderSnapshot.foregroundTiles.isEmpty())
    assertTrue(state.renderSnapshot.backgroundTiles.isNotEmpty())
    assertEquals(2, state.renderSnapshot.backgroundTiles.first().key.sampleSize)

    // 放行 sampleSize=1 解码完成，前景瓦片就绪后自动清空过渡背景瓦片
    gateSample1.complete(Unit)
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.isNotEmpty())
    assertEquals(1, state.renderSnapshot.foregroundTiles.first().key.sampleSize)
    assertTrue(state.renderSnapshot.backgroundTiles.isEmpty())

    // 测试退后台清理与回前台恢复
    Snapshot.withMutableSnapshot {
      state.isLifecycleActive = false
    }
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.isEmpty())
    assertNotNull(state.renderSnapshot.thumbnail)

    Snapshot.withMutableSnapshot {
      state.isLifecycleActive = true
    }
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.isNotEmpty())

    job.cancelAndJoin()
    assertEquals(1, closedCount)
  }

  @Test
  fun panningReusesMemoryCacheAndReportsInitFailureCleanly() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val decodedKeys = ArrayList<TileKey>()

    val fakeDecoder = object : RegionDecoder {
      override val imageSize: IntSize = IntSize(4096, 4096)
      override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap {
        if (sampleSize < 4) {
          decodedKeys.add(TileKey(sampleSize, region.top / (512 * sampleSize), region.left / (512 * sampleSize)))
        }
        return fakeImageBitmap(16, 16)
      }

      override fun close() = Unit
    }

    var viewport by mutableStateOf(
      SubsamplingViewport(
        scale = 2f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 0.2f, 0.2f),
      )
    )

    val state = SubsamplingState(
      source = SubsamplingImageSource.File("/mock/bus.png"),
      config = SubsamplingConfig(tileSize = 512, preloadMarginFraction = 0f, thumbnailMaxDimension = 1024),
      viewportProvider = { viewport },
      decoderFactory = { _, _ -> fakeDecoder },
      decodeDispatcher = dispatcher,
    )

    val job = launch(dispatcher) { state.run() }
    advanceUntilIdle()
    val countAfterFirstView = decodedKeys.size
    assertEquals(1, countAfterFirstView)

    // 平移到右下角再平移回左上角，左上角瓦片应直接命中内存 LRU 缓存，不重复触发 decodeRegion
    Snapshot.withMutableSnapshot {
      viewport = SubsamplingViewport(
        scale = 2f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0.8f, 0.8f, 1f, 1f),
      )
    }
    advanceUntilIdle()
    val countAfterPanAway = decodedKeys.size
    assertEquals(2, countAfterPanAway)

    Snapshot.withMutableSnapshot {
      viewport = SubsamplingViewport(
        scale = 2f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 0.2f, 0.2f),
      )
    }
    advanceUntilIdle()
    assertEquals(countAfterPanAway, decodedKeys.size)
    job.cancelAndJoin()

    // 验证初始化失败可观测且触发 onError
    var capturedError: Throwable? = null
    val brokenState = SubsamplingState(
      source = SubsamplingImageSource.File("/broken/map.jpg"),
      config = SubsamplingConfig.Default,
      viewportProvider = { SubsamplingViewport.Empty },
      decoderFactory = { _, _ -> throw IllegalArgumentException("Corrupted header") },
      decodeDispatcher = dispatcher,
      onError = { capturedError = it },
    )
    brokenState.run()
    assertIs<SubsamplingLoadState.Error>(brokenState.loadState)
    assertNotNull(capturedError)
  }

  @Test
  fun backgroundTilesAreOrderedCoarsestFirstAcrossMultiStepZoom() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    val imageSize = IntSize(8192, 8192)
    val gateTileCol1 = CompletableDeferred<Unit>()
    val gateSample1 = CompletableDeferred<Unit>()

    val partialDecoder = object : RegionDecoder {
      override val imageSize: IntSize = imageSize
      override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageBitmap {
        if (sampleSize == 2 && region.left > 0) {
          gateTileCol1.await()
        }
        if (sampleSize == 1) {
          gateSample1.await()
        }
        return fakeImageBitmap(16, 16)
      }

      override fun close() = Unit
    }

    // thumbnailSampleSize = 8 (8192 / 8 <= 1024)；先切到 sampleSize=4 等待就绪
    var viewport by mutableStateOf(
      SubsamplingViewport(
        scale = 2f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0f, 0f, 0.25f, 0.25f),
      )
    )
    val state = SubsamplingState(
      source = SubsamplingImageSource.File("/mock/campus.jpg"),
      config = SubsamplingConfig(tileSize = 512, preloadMarginFraction = 0f, thumbnailMaxDimension = 1024),
      viewportProvider = { viewport },
      decoderFactory = { _, _ -> partialDecoder },
      decodeDispatcher = dispatcher,
    )
    val job = launch(dispatcher) { state.run() }
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.all { it.key.sampleSize == 4 })

    // 放大到 sampleSize=2 且跨两列：col=0 立即完成，col=1 挂起，因此 sampleSize=4 仍保留在 backgroundTiles
    Snapshot.withMutableSnapshot {
      viewport = SubsamplingViewport(
        scale = 4f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0.1f, 0f, 0.2f, 0.1f),
      )
    }
    advanceUntilIdle()
    assertTrue(state.renderSnapshot.foregroundTiles.any { it.key.sampleSize == 2 })
    assertTrue(state.renderSnapshot.backgroundTiles.any { it.key.sampleSize == 4 })

    // 继续放大到 sampleSize=1（挂起），此时 backgroundTiles 同时保留 sampleSize=4 和 sampleSize=2
    Snapshot.withMutableSnapshot {
      viewport = SubsamplingViewport(
        scale = 8f,
        baseContentSize = Size(1024f, 1024f),
        visibleNormalizedRect = Rect(0.1f, 0f, 0.15f, 0.05f),
      )
    }
    advanceUntilIdle()

    val bgSampleSizes = state.renderSnapshot.backgroundTiles.map { it.key.sampleSize }
    assertTrue(bgSampleSizes.contains(4) && bgSampleSizes.contains(2), "Expected both 4 and 2 in $bgSampleSizes")
    // 必须按 sampleSize 降序排列（粗瓦片 4 在前先画，清晰瓦片 2 在后覆盖）
    assertEquals(bgSampleSizes.sortedDescending(), bgSampleSizes)

    gateTileCol1.complete(Unit)
    gateSample1.complete(Unit)
    job.cancelAndJoin()
  }

  private fun fakeImageBitmap(
    width: Int,
    height: Int,
    config: ImageBitmapConfig = ImageBitmapConfig.Argb8888,
  ): ImageBitmap = object : ImageBitmap {
    override val width: Int = width
    override val height: Int = height
    override val config: ImageBitmapConfig = config
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha: Boolean = true
    override fun readPixels(
      buffer: IntArray,
      startX: Int,
      startY: Int,
      width: Int,
      height: Int,
      bufferOffset: Int,
      stride: Int,
    ) = Unit

    override fun prepareToDraw() = Unit
  }
}
