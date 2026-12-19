package com.cyxbs.components.view.subsampling.gesture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FloatExponentialDecaySpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.generateDecayAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.cyxbs.components.view.subsampling.SubsamplingViewport
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 大图控件的平移/缩放状态。
 *
 * 只承担「容器尺寸 + 图片尺寸 + 缩放 + 平移」的几何计算与动画，不包含业务策略
 * （锁定、相机事件、点击命中判断等），业务侧可持有并委托给它来复用同一套视口换算与边界钳制。
 *
 * 内容布局约定：内层图片以 `fillMaxWidth().aspectRatio(ratio)` 居中绘制，
 * 因此缩放后的内容高度恒等于 `容器宽 / ratio`。
 *
 * @param minScale 最小缩放倍率
 * @param maxScale 最大缩放倍率
 * @param animationDurationMillis 动画时长
 * @param animationEasing 动画曲线
 */
@Stable
class SubsamplingTransformState(
  initialScale: Float = 1f,
  initialOffset: Offset = Offset.Zero,
  val minScale: Float = 1f,
  val maxScale: Float = 15f,
  private val animationDurationMillis: Int = 500,
  private val animationEasing: Easing = FastOutSlowInEasing,
) {
  /** 手势与布局所在的外层容器尺寸。 */
  var container: IntSize by mutableStateOf(IntSize.Zero)

  /** 解码器就绪后图片的原图像素尺寸，用于平移边界与视口换算。 */
  var imageSize: IntSize by mutableStateOf(IntSize.Zero)

  /** 图片宽高比，图片未就绪时为 0f。 */
  val imageAspectRatio: Float
    get() = if (imageSize.width > 0 && imageSize.height > 0) {
      imageSize.width.toFloat() / imageSize.height.toFloat()
    } else {
      0f
    }

  /** 容器中心点，也是缩放变换的基点。 */
  val center: Offset get() = Offset(container.width / 2f, container.height / 2f)

  var scale: Float by mutableStateOf(initialScale.coerceIn(minScale, maxScale))
    private set

  var offset: Offset by mutableStateOf(initialOffset)
    private set

  private val scaleAnim = Animatable(initialScale.coerceIn(minScale, maxScale))
  private val offsetAnim = Animatable(initialOffset, Offset.VectorConverter)
  private var scaleAnimationJob: Job? = null
  private var offsetAnimationJob: Job? = null

  /** 把任意倍率钳制到 [minScale]..[maxScale]。 */
  fun coerceScale(target: Float): Float = target.coerceIn(minScale, maxScale)

  /**
   * 应用一次手势：以 [centroid] 为焦点缩放 [zoom] 倍，并叠加平移 [pan]。
   *
   * 以焦点缩放会把焦点推开，这里按缩放比例把焦点拉回原位后再叠加手指平移，
   * 保证捏合/滚轮缩放时手指或鼠标指向的位置不漂移。
   */
  fun applyGesture(centroid: Offset, pan: Offset, zoom: Float) {
    if (imageAspectRatio <= 0f) return
    stop()
    val newScale = coerceScale(scale * zoom)
    val scaleRatio = newScale / scale
    val offCenter = centroid - center
    val rawOffset = offset * scaleRatio + offCenter * (1f - scaleRatio) + pan
    scale = newScale
    offset = clampOffset(rawOffset, newScale)
  }

  /** 取消进行中的动画。 */
  fun stop() {
    scaleAnimationJob?.cancel()
    offsetAnimationJob?.cancel()
  }

  /** 带动画地修改缩放，只影响缩放。 */
  suspend fun animateScale(target: Float) = coroutineScope {
    scaleAnimationJob?.cancel()
    val animationJob = launch {
      // 手势可能直接改过状态，动画从当前显示值接续
      scaleAnim.snapTo(scale)
      scaleAnim.animateTo(
        targetValue = coerceScale(target),
        animationSpec = tween(animationDurationMillis, easing = animationEasing),
      ) {
        scale = value
      }
    }
    scaleAnimationJob = animationJob
    animationJob.join()
  }

  /** 带动画地修改平移，只影响平移。 */
  suspend fun animateOffset(target: Offset) = coroutineScope {
    offsetAnimationJob?.cancel()
    val animationJob = launch {
      offsetAnim.snapTo(offset)
      offsetAnim.animateTo(
        targetValue = target,
        animationSpec = tween(animationDurationMillis, easing = animationEasing),
      ) {
        offset = value
      }
    }
    offsetAnimationJob = animationJob
    animationJob.join()
  }

  /** 带动画地同时移动缩放与平移。 */
  suspend fun animateTo(targetScale: Float, targetOffset: Offset) {
    coroutineScope {
      launch { animateScale(targetScale) }
      launch { animateOffset(targetOffset) }
    }
  }

  /** 单指甩动后的惯性衰减滑动，撞到图片边界后自动钳制收敛。 */
  suspend fun fling(velocity: Offset) = coroutineScope {
    if (imageAspectRatio <= 0f) return@coroutineScope
    val containerWidth = container.width.toFloat()
    val containerHeight = container.height.toFloat()
    if (containerWidth <= 0f || containerHeight <= 0f) return@coroutineScope
    scaleAnimationJob?.cancel()
    offsetAnimationJob?.cancel()
    val decaySpec = FloatExponentialDecaySpec(frictionMultiplier = 2.2f)
      .generateDecayAnimationSpec<Offset>()
    val animationJob = launch {
      val currentScale = scale
      val baseContentHeight = containerWidth / imageAspectRatio
      val maxX = ((containerWidth * currentScale - containerWidth) / 2f).coerceAtLeast(0f)
      val maxY = ((baseContentHeight * currentScale - containerHeight) / 2f).coerceAtLeast(0f)
      // 使用独立 Animatable 实例承载衰减，避免与并发 fling/animateOffset 竞争共享 offsetAnim 的 bounds
      val flingAnim = Animatable(clampOffset(offset, currentScale), Offset.VectorConverter)
      flingAnim.updateBounds(
        lowerBound = Offset(-maxX, -maxY),
        upperBound = Offset(maxX, maxY),
      )
      flingAnim.animateDecay(
        initialVelocity = velocity,
        animationSpec = decaySpec,
      ) {
        offset = value
      }
    }
    offsetAnimationJob = animationJob
    animationJob.join()
  }

  /** 把平移量限制在图片边界内，避免拖出空白。 */
  fun clampOffset(offset: Offset, scale: Float): Offset {
    val containerWidth = container.width.toFloat()
    val containerHeight = container.height.toFloat()
    if (containerWidth <= 0f || containerHeight <= 0f || imageAspectRatio <= 0f) return Offset.Zero
    val baseContentHeight = containerWidth / imageAspectRatio
    val maxX = ((containerWidth * scale - containerWidth) / 2f).coerceAtLeast(0f)
    val maxY = ((baseContentHeight * scale - containerHeight) / 2f).coerceAtLeast(0f)
    return Offset(
      x = offset.x.coerceIn(-maxX, maxX),
      y = offset.y.coerceIn(-maxY, maxY),
    )
  }

  /** 当前变换下的分片视口。 */
  fun viewport(): SubsamplingViewport = SubsamplingViewport.fromCenteredAspectRatio(
    containerSize = container,
    imageAspectRatio = imageAspectRatio,
    scale = scale,
    offset = offset,
  )
}
