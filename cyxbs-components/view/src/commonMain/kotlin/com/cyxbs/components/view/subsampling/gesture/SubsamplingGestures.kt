package com.cyxbs.components.view.subsampling.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.util.fastAny
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * 大图控件的触摸手势检测：平移、缩放、单击、双击与长按。
 *
 * 与官方 `detectTransformGestures` 的差异在于会检查事件是否已被消费：手势为兼容 marker
 * 等子元素开启了 `requireUnconsumed = false`，若不判断消费状态，点击或拖动 marker 时会
 * 连带触发底图的点击与平移。
 */
suspend fun PointerInputScope.detectSubsamplingGestures(
  panZoomLock: Boolean = false,
  gestureStart: () -> Unit = {},
  gestureEnd: (Boolean) -> Unit = {},
  onTap: (Offset) -> Unit = {},
  onDoubleTap: (Offset) -> Unit = {},
  onFling: (velocity: Offset) -> Unit = {},
  onGesture: (centroid: Offset, pan: Offset, zoom: Float, rotation: Float, event: PointerEvent) -> Boolean,
) {
  var lastReleaseUptime = 0L
  var lastTapPosition = Offset.Zero
  supervisorScope {
    var singleTapJob: Job? = null
    val velocityTracker = VelocityTracker()
    awaitEachGesture {
      var rotation = 0f
      var zoom = 1f
      var pan = Offset.Zero
      var pastTouchSlop = false
      var hadMultiTouch = false
      var gestureCanceled = false
      val touchSlop = viewConfiguration.touchSlop
      val doubleTapSlop = touchSlop * 6f
      var lockedToPanZoom = false
      velocityTracker.resetTracking()

      val down = awaitFirstDown(requireUnconsumed = false)
      velocityTracker.addPosition(down.uptimeMillis, down.position)
      // 新手指按下时立即取消上一次单击延迟回调，避免双击后拖动手势中途误触发旧单击
      singleTapJob?.cancel()
      singleTapJob = null
      val isDownConsumed = down.isConsumed
      val downUptime = down.uptimeMillis
      // 双击窗口以“第二次按下 - 第一次抬手”判定（标准系统语义），避免第二次按压停留稍久被误判为单击
      val isSecondTapInWindow =
        lastReleaseUptime != 0L &&
          (downUptime - lastReleaseUptime) <= viewConfiguration.doubleTapTimeoutMillis &&
          (down.position - lastTapPosition).getDistance() <= doubleTapSlop
      var releasedEvent: PointerEvent? = null
      gestureStart()
      do {
        val event = awaitPointerEvent()
        if (event.type == PointerEventType.Release) releasedEvent = event
        val canceled = event.changes.fastAny { it.isConsumed }
        if (canceled) {
          gestureCanceled = true
        } else {
          if (event.changes.size > 1) {
            hadMultiTouch = true
            velocityTracker.resetTracking()
          } else if (!hadMultiTouch && event.changes.size == 1) {
            val change = event.changes.first()
            if (change.pressed) {
              velocityTracker.addPosition(change.uptimeMillis, change.position)
            }
          }
          val zoomChange = event.calculateZoom()
          val rotationChange = event.calculateRotation()
          val panChange = event.calculatePan()

          if (!pastTouchSlop) {
            zoom *= zoomChange
            rotation += rotationChange
            pan += panChange

            val centroidSize = event.calculateCentroidSize(useCurrent = false)
            val zoomMotion = abs(1 - zoom) * centroidSize
            val rotationMotion = abs(rotation * PI.toFloat() * centroidSize / 180f)
            val panMotion = pan.getDistance()

            if (zoomMotion > touchSlop || rotationMotion > touchSlop || panMotion > touchSlop) {
              pastTouchSlop = true
              lockedToPanZoom = panZoomLock && rotationMotion < touchSlop
            }
          }
          if (pastTouchSlop) {
            val centroid = event.calculateCentroid(useCurrent = false)
            val effectiveRotation = if (lockedToPanZoom) 0f else rotationChange
            if (effectiveRotation != 0f || zoomChange != 1f || panChange != Offset.Zero) {
              if (!onGesture(centroid, panChange, zoomChange, effectiveRotation, event)) {
                gestureCanceled = true
                break
              }
            }
          }
        }
      } while (!canceled && event.changes.fastAny { it.pressed })

      if (pastTouchSlop || gestureCanceled || isDownConsumed) {
        lastReleaseUptime = 0L
      }

      if (pastTouchSlop && !hadMultiTouch && !isDownConsumed && !gestureCanceled && releasedEvent != null) {
        val velocity = velocityTracker.calculateVelocity()
        if (hypot(velocity.x.toDouble(), velocity.y.toDouble()) > 150.0) {
          onFling(Offset(velocity.x, velocity.y))
        }
      } else if (!pastTouchSlop && !isDownConsumed && !gestureCanceled) {
        releasedEvent?.let { event ->
          val releaseChange = event.changes.firstOrNull() ?: return@let
          val position = releaseChange.position
          val releaseUptime = releaseChange.uptimeMillis
          val downDuration = releaseUptime - downUptime
          if (isSecondTapInWindow) {
            lastReleaseUptime = 0L
            singleTapJob?.cancel()
            singleTapJob = null
            onDoubleTap(position)
          } else if (downDuration < viewConfiguration.longPressTimeoutMillis) {
            lastReleaseUptime = releaseUptime
            lastTapPosition = position
            singleTapJob = launch(Dispatchers.Main) {
              delay(viewConfiguration.doubleTapTimeoutMillis)
              onTap(position)
            }
          } else {
            lastReleaseUptime = 0L
          }
        }
      }

      gestureEnd(pastTouchSlop)
    }
  }
}

/**
 * 滚轮/触控板滚动缩放检测。
 *
 * 鼠标滚轮与触控板双指滚动都只产生 Scroll 事件（没有 down/release），因此单独开循环监听。
 * 桌面端 Compose 不会投递触控板捏合事件，双指滚动是唯一可用的连续缩放手势，
 * 故这里不要求按住 Ctrl/Shift。
 *
 * @param scrollSensitivity 滚动灵敏度，绝对值越大缩放越快
 * @param scrollBase 每单位滚动的缩放基数
 * @param onZoom 缩放回调，返回 true 表示事件已被消费
 */
suspend fun PointerInputScope.detectSubsamplingScrollGestures(
  scrollSensitivity: Float = 0.8f,
  scrollBase: Float = 1.1f,
  onZoom: (centroid: Offset, zoom: Float) -> Boolean,
) {
  awaitEachGesture {
    while (true) {
      val event = awaitPointerEvent()
      if (event.type != PointerEventType.Scroll) continue
      val change = event.changes.firstOrNull() ?: continue
      if (change.isConsumed) continue

      // 普通滚轮的增量在 y；按住 Shift 或触控板横向滚动时增量在 x
      val delta = change.scrollDelta.y.takeIf { it != 0f } ?: change.scrollDelta.x
      if (delta == 0f) continue

      // 向下滚动对应缩小，故取反
      val zoom = scrollBase.pow(-delta * scrollSensitivity)
      if (onZoom(change.position, zoom)) {
        change.consume()
      }
    }
  }
}
