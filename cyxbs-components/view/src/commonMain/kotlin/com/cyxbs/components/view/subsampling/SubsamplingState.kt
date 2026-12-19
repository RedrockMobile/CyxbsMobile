package com.cyxbs.components.view.subsampling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cyxbs.components.utils.extensions.log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val LOG_TAG = "SubsamplingCanvas"

/** 大图分片解码器的加载生命周期状态 */
@Immutable
sealed interface SubsamplingLoadState {
  data object Idle : SubsamplingLoadState
  data object Loading : SubsamplingLoadState
  data class Ready(val imageSize: IntSize) : SubsamplingLoadState
  data class Error(val throwable: Throwable) : SubsamplingLoadState
}

@Immutable
internal data class RenderedTile(
  val key: TileKey,
  val srcRect: IntRect,
  val normalizedRect: Rect,
  val bitmap: ImageBitmap,
)

@Immutable
internal data class RenderSnapshot(
  val imageSize: IntSize = IntSize.Zero,
  val thumbnail: ImageBitmap? = null,
  val backgroundTiles: List<RenderedTile> = emptyList(),
  val foregroundTiles: List<RenderedTile> = emptyList(),
)

/**
 * 超大图分片渲染核心状态机。
 *
 * 通过惰性函数 [viewportProvider] 在 `snapshotFlow` 中追踪视口，避免手势期间触发 Composable 重组；
 * 所有瓦片缓存、前景/背景过渡列表均在单一协调协程内串行更新，耗时切片解码分发至受限并发池执行，
 * 从根源上消除锁竞争、信号丢失与并发容器异常。
 */
@Stable
class SubsamplingState internal constructor(
  val source: SubsamplingImageSource?,
  val config: SubsamplingConfig,
  private val viewportProvider: () -> SubsamplingViewport,
  private val decoderFactory: RegionDecoderFactory,
  private val decodeDispatcher: CoroutineDispatcher,
  private val onError: ((Throwable) -> Unit)? = null,
) {
  var loadState: SubsamplingLoadState by mutableStateOf(SubsamplingLoadState.Idle)
    private set

  /** 原图经方向矫正后的正向展示像素尺寸；未就绪时为 [IntSize.Zero] */
  val intrinsicSize: IntSize
    get() = (loadState as? SubsamplingLoadState.Ready)?.imageSize ?: IntSize.Zero

  internal var renderSnapshot: RenderSnapshot by mutableStateOf(
    value = RenderSnapshot(),
    policy = referentialEqualityPolicy(),
  )
    private set

  internal var isLifecycleActive: Boolean by mutableStateOf(true)

  internal fun updateViewportProvider(provider: () -> SubsamplingViewport) {
    latestViewportProvider = provider
  }

  private var latestViewportProvider: () -> SubsamplingViewport = viewportProvider

  @OptIn(ExperimentalCoroutinesApi::class)
  internal suspend fun run() {
    val currentSource = source
    if (currentSource == null) {
      loadState = SubsamplingLoadState.Idle
      renderSnapshot = RenderSnapshot()
      return
    }

    loadState = SubsamplingLoadState.Loading
    renderSnapshot = RenderSnapshot()

    var decoder: RegionDecoder? = null
    try {
      val createdDecoder = withContext(decodeDispatcher) {
        decoderFactory.create(currentSource, config)
      }
      decoder = createdDecoder
      val imageSize = createdDecoder.imageSize
      if (imageSize.width <= 0 || imageSize.height <= 0) {
        throw IllegalStateException("Decoded invalid image dimensions: $imageSize")
      }

      val thumbnailSampleSize = TileGridCalculator.calculateThumbnailSampleSize(
        imageSize = imageSize,
        maxDimension = config.thumbnailMaxDimension,
      )
      val fullRect = IntRect(0, 0, imageSize.width, imageSize.height)
      val thumbnail = withContext(decodeDispatcher) {
        createdDecoder.decodeRegion(fullRect, thumbnailSampleSize)
      } ?: throw IllegalStateException(
        "Failed to decode base thumbnail (size=$imageSize, sampleSize=$thumbnailSampleSize)"
      )

      loadState = SubsamplingLoadState.Ready(imageSize)
      renderSnapshot = RenderSnapshot(
        imageSize = imageSize,
        thumbnail = thumbnail,
      )

      val workerDispatcher = decodeDispatcher.limitedParallelism(config.decoderParallelism)

      // 结构化并发作用域：退出时自动取消所有在途瓦片解码协程并等待底层调用返回，随后在 finally 安全关闭 decoder
      coroutineScope {
        val memoryCache = TileMemoryCache(config.maxMemoryCacheBytes)
        val gridCache = HashMap<Int, List<TileSpec>>()
        val activeJobs = HashMap<TileKey, Job>()
        val loadedForeground = LinkedHashMap<TileKey, RenderedTile>()
        var retainedBackground: List<RenderedTile> = emptyList()
        var activeSampleSize: Int = thumbnailSampleSize
        var currentTargetSpecs: List<TileSpec> = emptyList()
        var latestViewport: SubsamplingViewport = SubsamplingViewport.Empty

        fun expandedVisibleRect(viewport: SubsamplingViewport): Rect {
          val vis = viewport.visibleNormalizedRect
          if (vis.isEmpty) return Rect.Zero
          val marginX = vis.width * config.preloadMarginFraction
          val marginY = vis.height * config.preloadMarginFraction
          return Rect(
            left = (vis.left - marginX).coerceIn(0f, 1f),
            top = (vis.top - marginY).coerceIn(0f, 1f),
            right = (vis.right + marginX).coerceIn(0f, 1f),
            bottom = (vis.bottom + marginY).coerceIn(0f, 1f),
          )
        }

        fun publishSnapshot() {
          val foregroundList = ArrayList<RenderedTile>(currentTargetSpecs.size)
          for (spec in currentTargetSpecs) {
            val tile = loadedForeground[spec.key]
            if (tile != null) {
              foregroundList.add(tile)
            }
          }

          val coreVis = latestViewport.visibleNormalizedRect
          val hasCoreSpecs = currentTargetSpecs.any { it.normalizedRect.overlaps(coreVis) }
          val coreFullyCovered = hasCoreSpecs && currentTargetSpecs.all { spec ->
            !spec.normalizedRect.overlaps(coreVis) || loadedForeground.containsKey(spec.key)
          }

          if (coreFullyCovered || currentTargetSpecs.isEmpty()) {
            retainedBackground = emptyList()
          } else if (retainedBackground.isNotEmpty()) {
            val expanded = expandedVisibleRect(latestViewport)
            retainedBackground = retainedBackground.filter { it.normalizedRect.overlaps(expanded) }
          }

          val newSnapshot = RenderSnapshot(
            imageSize = imageSize,
            thumbnail = thumbnail,
            backgroundTiles = retainedBackground,
            foregroundTiles = foregroundList,
          )
          if (!isSameSnapshotFast(renderSnapshot, newSnapshot)) {
            renderSnapshot = newSnapshot
          }
        }

        var levelDebounceJob: Job? = null

        fun clearHighResTiles(clearCache: Boolean) {
          levelDebounceJob?.cancel()
          levelDebounceJob = null
          for (job in activeJobs.values) {
            job.cancel()
          }
          activeJobs.clear()
          loadedForeground.clear()
          retainedBackground = emptyList()
          currentTargetSpecs = emptyList()
          activeSampleSize = thumbnailSampleSize
          if (clearCache) {
            memoryCache.clear()
          }
          createdDecoder.trimMemory()
          val baseOnly = RenderSnapshot(imageSize = imageSize, thumbnail = thumbnail)
          if (renderSnapshot != baseOnly) {
            renderSnapshot = baseOnly
          }
        }

        snapshotFlow { isLifecycleActive to latestViewportProvider() }
          .distinctUntilChanged { old, new ->
            old.first == new.first && isQuantizedViewportEqual(old.second, new.second)
          }
          .conflate()
          .collect { (active, viewport) ->
            latestViewport = viewport
            if (!active) {
              clearHighResTiles(clearCache = true)
              return@collect
            }

            if (viewport.isEmpty) {
              return@collect
            }

            val sampleSize = TileGridCalculator.calculateSampleSize(
              imageSize = imageSize,
              baseContentSize = viewport.baseContentSize,
              scale = viewport.scale,
            )

            // 处于全身浏览或缩小状态时，常驻缩略底图已具备足够清晰度，无需加载分片瓦片
            if (sampleSize >= thumbnailSampleSize) {
              clearHighResTiles(clearCache = false)
              return@collect
            }

            val grid = gridCache.getOrPut(sampleSize) {
              TileGridCalculator.buildTileGrid(
                imageSize = imageSize,
                sampleSize = sampleSize,
                tileSize = config.tileSize,
              )
            }
            val visibleSpecs = TileGridCalculator.selectVisibleTiles(
              grid = grid,
              visibleNormalizedRect = viewport.visibleNormalizedRect,
              preloadMarginFraction = config.preloadMarginFraction,
            )

            val sampleSizeChanged = sampleSize != activeSampleSize
            if (sampleSizeChanged) {
              // 跨采样率层级缩放时保留旧层级清晰瓦片垫底，降序排列（粗层在下、细层在上），待新瓦片覆盖核心可见区后自动清空
              if (loadedForeground.isNotEmpty() || retainedBackground.isNotEmpty()) {
                val expanded = expandedVisibleRect(viewport)
                retainedBackground = buildList {
                  addAll(retainedBackground)
                  addAll(loadedForeground.values)
                }
                  .filter { it.normalizedRect.overlaps(expanded) }
                  .distinctBy { it.key }
                  .sortedByDescending { it.key.sampleSize }
              }
              levelDebounceJob?.cancel()
              levelDebounceJob = null
              for (job in activeJobs.values) {
                job.cancel()
              }
              activeJobs.clear()
              loadedForeground.clear()
              activeSampleSize = sampleSize
            }

            currentTargetSpecs = visibleSpecs
            val targetKeys = HashSet<TileKey>(visibleSpecs.size * 2)
            for (spec in visibleSpecs) {
              targetKeys.add(spec.key)
            }

            // 取消已滑出扩展视口的在途解码任务，避免过期 IO 阻塞当前视口瓦片
            val jobIter = activeJobs.entries.iterator()
            while (jobIter.hasNext()) {
              val entry = jobIter.next()
              if (entry.key !in targetKeys) {
                entry.value.cancel()
                jobIter.remove()
              }
            }

            val fgIter = loadedForeground.entries.iterator()
            while (fgIter.hasNext()) {
              if (fgIter.next().key !in targetKeys) {
                fgIter.remove()
              }
            }

            val missingSpecs = ArrayList<TileSpec>()
            for (spec in visibleSpecs) {
              val key = spec.key
              if (loadedForeground.containsKey(key)) continue

              val cached = memoryCache.get(key)
              if (cached != null) {
                loadedForeground[key] = RenderedTile(
                  key = key,
                  srcRect = spec.srcRect,
                  normalizedRect = spec.normalizedRect,
                  bitmap = cached,
                )
                continue
              }

              if (!activeJobs.containsKey(key)) {
                missingSpecs.add(spec)
              }
            }

            fun dispatchMissingTiles(specsToDecode: List<TileSpec>, expectedSampleSize: Int) {
              for (spec in specsToDecode) {
                val key = spec.key
                if (key.sampleSize != activeSampleSize || loadedForeground.containsKey(key) || activeJobs.containsKey(key)) {
                  continue
                }
                activeJobs[key] = launch {
                  val decoded = try {
                    withContext(workerDispatcher) {
                      createdDecoder.decodeRegion(spec.srcRect, key.sampleSize)
                    }
                  } catch (ce: CancellationException) {
                    throw ce
                  } catch (t: Throwable) {
                    log(
                      LOG_TAG,
                      "Tile decode degraded: sampleSize=${key.sampleSize}, row=${key.row}, col=${key.col}, reason=${t::class.simpleName}: ${t.message}"
                    )
                    null
                  }

                  activeJobs.remove(key)
                  if (decoded != null && key.sampleSize == expectedSampleSize && key.sampleSize == activeSampleSize) {
                    val protectedKeys = currentTargetSpecs.mapTo(HashSet()) { it.key }
                    memoryCache.put(key, decoded, protectedKeys = protectedKeys)
                    if (key in protectedKeys) {
                      loadedForeground[key] = RenderedTile(
                        key = key,
                        srcRect = spec.srcRect,
                        normalizedRect = spec.normalizedRect,
                        bitmap = decoded,
                      )
                      publishSnapshot()
                    }
                  }
                }
              }
            }

            if (missingSpecs.isNotEmpty()) {
              if (sampleSizeChanged) {
                // 仅在真正跨层级时启动 64ms 防抖，避免不可中断的原生 decodeRegion 占满解码线程池
                val targetSample = sampleSize
                levelDebounceJob?.cancel()
                levelDebounceJob = launch {
                  delay(64L)
                  if (activeSampleSize == targetSample) {
                    dispatchMissingTiles(currentTargetSpecs, targetSample)
                  }
                }
              } else if (levelDebounceJob?.isActive != true) {
                // 同层级拖动若防抖正在倒计时，不重置定时器，待其自然触发以免饥饿；否则立即派发
                dispatchMissingTiles(missingSpecs, sampleSize)
              }
            }

            publishSnapshot()
          }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      log(
        LOG_TAG,
        "Decoder initialization failed (sourceType=${currentSource::class.simpleName}): ${t::class.simpleName}: ${t.message}"
      )
      loadState = SubsamplingLoadState.Error(t)
      renderSnapshot = RenderSnapshot()
      onError?.invoke(t)
    } finally {
      try {
        decoder?.close()
      } catch (t: Throwable) {
        log(LOG_TAG, "Decoder close warning: ${t::class.simpleName}: ${t.message}")
      }
    }
  }
}

private fun isQuantizedViewportEqual(a: SubsamplingViewport, b: SubsamplingViewport): Boolean {
  if (a.isEmpty && b.isEmpty) return true
  if (a.isEmpty != b.isEmpty) return false
  val ra = a.visibleNormalizedRect
  val rb = b.visibleNormalizedRect
  return (a.scale * 200f).roundToInt() == (b.scale * 200f).roundToInt() &&
    a.baseContentSize.width.roundToInt() == b.baseContentSize.width.roundToInt() &&
    a.baseContentSize.height.roundToInt() == b.baseContentSize.height.roundToInt() &&
    (ra.left * 1000f).roundToInt() == (rb.left * 1000f).roundToInt() &&
    (ra.top * 1000f).roundToInt() == (rb.top * 1000f).roundToInt() &&
    (ra.right * 1000f).roundToInt() == (rb.right * 1000f).roundToInt() &&
    (ra.bottom * 1000f).roundToInt() == (rb.bottom * 1000f).roundToInt()
}

/**
 * 创建并记住跨平台超大图分片加载状态机。
 *
 * @param source 图片数据源（推荐传入本地文件路径 [SubsamplingImageSource.File]）
 * @param viewport 惰性读取当前可见视口的函数，手势高频变换期间不会引发外层 Composable 重组
 * @param config 分片尺寸、并发数、内存 LRU 预算与像素格式配置
 * @param onError 解码器初始化失败时的错误回调
 */
@Composable
fun rememberSubsamplingState(
  source: SubsamplingImageSource?,
  viewport: () -> SubsamplingViewport,
  config: SubsamplingConfig = SubsamplingConfig.Default,
  onError: ((Throwable) -> Unit)? = null,
): SubsamplingState {
  val latestOnError by rememberUpdatedState(onError)
  val state = remember(source, config) {
    SubsamplingState(
      source = source,
      config = config,
      viewportProvider = viewport,
      decoderFactory = { src, cfg -> createPlatformRegionDecoder(src, cfg) },
      decodeDispatcher = subsamplingDecodeDispatcher,
      onError = { latestOnError?.invoke(it) },
    )
  }
  state.updateViewportProvider(viewport)

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(state, lifecycleOwner) {
    val lifecycle = lifecycleOwner.lifecycle
    state.isLifecycleActive = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    val observer = LifecycleEventObserver { _, _ ->
      state.isLifecycleActive = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
    }
  }

  LaunchedEffect(state) {
    state.run()
  }

  return state
}

private fun isSameSnapshotFast(a: RenderSnapshot, b: RenderSnapshot): Boolean {
  if (a === b) return true
  if (a.imageSize != b.imageSize ||
    a.thumbnail !== b.thumbnail ||
    a.backgroundTiles.size != b.backgroundTiles.size ||
    a.foregroundTiles.size != b.foregroundTiles.size
  ) {
    return false
  }
  for (i in a.foregroundTiles.indices) {
    if (a.foregroundTiles[i].key != b.foregroundTiles[i].key) return false
  }
  for (i in a.backgroundTiles.indices) {
    if (a.backgroundTiles[i].key != b.backgroundTiles[i].key) return false
  }
  return true
}
