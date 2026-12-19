package com.cyxbs.pages.map.util

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/**
 * @Desc : compose组件添加点击效果（基于 Modifier.Node 实现，消除 Modifier.composed 子组合开销）
 * @Author : zzx
 * @Date : 2025/12/1 15:07
 */

fun Modifier.clickAnimation(
  onClick: () -> Unit = {}
): Modifier = this then ClickAnimationElement(onClick)

private class ClickAnimationElement(
  private val onClick: () -> Unit,
) : ModifierNodeElement<ClickAnimationNode>() {
  override fun create(): ClickAnimationNode = ClickAnimationNode(onClick)

  override fun update(node: ClickAnimationNode) {
    node.onClick = onClick
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "clickAnimation"
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ClickAnimationElement) return false
    return onClick === other.onClick
  }

  override fun hashCode(): Int = onClick.hashCode()
}

private class ClickAnimationNode(
  var onClick: () -> Unit,
) : DelegatingNode(), LayoutModifierNode {
  private val scale = Animatable(1f)
  private var pressJob: Job? = null

  init {
    delegate(
      SuspendingPointerInputModifierNode {
        detectTapGestures(
          onTap = { onClick() },
          onPress = {
            pressJob?.cancel()
            pressJob = coroutineScope.launch {
              scale.animateTo(0.9f, spring(stiffness = Spring.StiffnessHigh))
            }
            try {
              tryAwaitRelease()
            } finally {
              pressJob?.cancel()
              pressJob = null
              if (isAttached) {
                coroutineScope.launch {
                  scale.animateTo(1f, spring(stiffness = Spring.StiffnessMedium))
                }
              }
            }
          },
        )
      },
    )
  }

  override fun onAttach() {
    if (scale.value != 1f) {
      coroutineScope.launch { scale.snapTo(1f) }
    }
  }

  override fun onDetach() {
    pressJob?.cancel()
    pressJob = null
  }

  override fun MeasureScope.measure(
    measurable: Measurable,
    constraints: Constraints,
  ): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) {
      placeable.placeWithLayer(0, 0) {
        scaleX = scale.value
        scaleY = scale.value
      }
    }
  }
}

fun Modifier.clickCompass(
  rotation: Float = 17f,
  onClick: () -> Unit = {}
): Modifier = this then ClickCompassElement(rotation, onClick)

private class ClickCompassElement(
  private val rotation: Float,
  private val onClick: () -> Unit,
) : ModifierNodeElement<ClickCompassNode>() {
  override fun create(): ClickCompassNode = ClickCompassNode(rotation, onClick)

  override fun update(node: ClickCompassNode) {
    node.rotation = rotation
    node.onClick = onClick
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "clickCompass"
    properties["rotation"] = rotation
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ClickCompassElement) return false
    return rotation == other.rotation && onClick === other.onClick
  }

  override fun hashCode(): Int = 31 * rotation.hashCode() + onClick.hashCode()
}

private class ClickCompassNode(
  var rotation: Float,
  var onClick: () -> Unit,
) : DelegatingNode(), LayoutModifierNode, LayoutAwareModifierNode {
  private val rotationX = Animatable(0f)
  private val rotationY = Animatable(0f)
  private var size = IntSize.Zero
  private var pressJob: Job? = null

  init {
    delegate(
      SuspendingPointerInputModifierNode {
        detectTapGestures(
          onTap = { onClick() },
          onPress = { offset ->
            if (size == IntSize.Zero) return@detectTapGestures
            val centerX = size.width / 2f
            val centerY = size.height / 2f
            val dx = offset.x - centerX
            val dy = offset.y - centerY
            pressJob?.cancel()
            pressJob = coroutineScope.launch {
              if (abs(dx) > abs(dy)) {
                rotationY.animateTo(rotation * sign(dx), spring(stiffness = Spring.StiffnessHigh))
              } else {
                rotationX.animateTo(rotation * -sign(dy), spring(stiffness = Spring.StiffnessHigh))
              }
            }
            try {
              tryAwaitRelease()
            } finally {
              pressJob?.cancel()
              pressJob = null
              if (isAttached) {
                coroutineScope.launch {
                  rotationX.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
                }
                coroutineScope.launch {
                  rotationY.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
                }
              }
            }
          },
        )
      },
    )
  }

  override fun onAttach() {
    if (rotationX.value != 0f || rotationY.value != 0f) {
      coroutineScope.launch {
        rotationX.snapTo(0f)
        rotationY.snapTo(0f)
      }
    }
  }

  override fun onDetach() {
    pressJob?.cancel()
    pressJob = null
  }

  override fun onRemeasured(size: IntSize) {
    this.size = size
  }

  override fun MeasureScope.measure(
    measurable: Measurable,
    constraints: Constraints,
  ): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) {
      placeable.placeWithLayer(0, 0) {
        rotationX = this@ClickCompassNode.rotationX.value
        rotationY = this@ClickCompassNode.rotationY.value
      }
    }
  }
}
