package com.cyxbs.pages.map.util

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * 首次进入地图 `1x` 全览停留等待自动聚焦期间的手势防护策略（可配置项）。
 */
enum class InitialFocusGesturePolicy {
  /** 停留期间在地图外层拦截指针事件，保证自动聚焦动画完整平滑过渡。 */
  BlockDuringHold,

  /** 停留期间若用户主动操作地图，立即取消自动聚焦把控制权交给用户。 */
  CancelOnUserInteraction,

  /** 不做额外手势干预。 */
  None,
}

/**
 * 地图首次自动聚焦策略配置。
 *
 * 将「平台差异化的 `1x` 停留时长」与「停留期间的手势防护策略」收拢为纯配置对象，
 * 避免在 UI 组件或底层 `TileStream` 中散落平台判断与状态分支。
 *
 * @param holdDurationMillis 底图源就绪后在 `1x` 全览停留的时长（毫秒），用于与后台高清预热并行重叠
 * @param gesturePolicy 停留期间对地图区域手势的处理策略
 */
@Immutable
data class MapInitialFocusPolicy(
  val holdDurationMillis: Long = defaultInitialFocusHoldMillis(),
  val gesturePolicy: InitialFocusGesturePolicy = InitialFocusGesturePolicy.BlockDuringHold,
) {
  init {
    require(holdDurationMillis >= 0L) { "holdDurationMillis must be >= 0, actual=$holdDurationMillis" }
  }

  companion object {
    val Default = MapInitialFocusPolicy()
  }
}

/** 各平台默认的 `1x` 全览停留时长（iOS 500ms / Android 与其他端 250ms）。 */
internal expect fun defaultInitialFocusHoldMillis(): Long

/**
 * 根据 [policy] 在地图画布外层统一执行首次聚焦停留期的手势防护（不影响顶部搜索栏、返回按钮及弹窗）：
 * - [InitialFocusGesturePolicy.BlockDuringHold]：在 `Initial` 阶段消费指针事件，阻止下发给底层画布；
 * - [InitialFocusGesturePolicy.CancelOnUserInteraction]：在 `Initial` 阶段只读监听首次触摸/滚动事件（不消费）并触发 [onUserInteraction]；
 * - [InitialFocusGesturePolicy.None]：不做额外处理。
 */
internal fun Modifier.initialFocusGestureGuard(
  policy: InitialFocusGesturePolicy,
  active: Boolean,
  onUserInteraction: () -> Unit,
): Modifier {
  if (!active || policy == InitialFocusGesturePolicy.None) return this
  return pointerInput(policy) {
    awaitPointerEventScope {
      while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        when (policy) {
          InitialFocusGesturePolicy.BlockDuringHold -> event.changes.forEach { it.consume() }
          InitialFocusGesturePolicy.CancelOnUserInteraction -> onUserInteraction()
          InitialFocusGesturePolicy.None -> Unit
        }
      }
    }
  }
}
