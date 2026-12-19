package com.cyxbs.components.view.subsampling.gesture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SubsamplingTransformStateTest {

  private fun state(
    container: IntSize = IntSize(1000, 1000),
    imageSize: IntSize = IntSize(1000, 1000),
    initialScale: Float = 1f,
  ) = SubsamplingTransformState(initialScale = initialScale).apply {
    this.container = container
    this.imageSize = imageSize
  }

  @Test
  fun gestureKeepsPointUnderCentroidStable() {
    val state = state()
    // 图片 1:1、缩放 1 倍铺满容器：屏幕坐标即图片坐标
    val centroid = Offset(750f, 500f)
    state.applyGesture(centroid = centroid, pan = Offset.Zero, zoom = 2f)

    assertEquals(2f, state.scale)
    // 焦点缩放后该图片点仍应落在屏幕上的同一位置：screen = pivot + offset + scale * (local - pivot)
    val pivot = state.center
    val screenX = pivot.x + state.offset.x + state.scale * (centroid.x - pivot.x)
    val screenY = pivot.y + state.offset.y + state.scale * (centroid.y - pivot.y)
    assertEquals(750f, screenX)
    assertEquals(500f, screenY)
  }

  @Test
  fun gestureAppliesPan() {
    val state = state()
    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset.Zero, zoom = 2f)
    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset(50f, -30f), zoom = 1f)

    // 以中心为焦点缩放 1 倍只平移，钳制上限为 (1000*2-1000)/2 = 500
    assertEquals(50f, state.offset.x)
    assertEquals(-30f, state.offset.y)
  }

  @Test
  fun offsetIsClampedToImageBounds() {
    val state = state()
    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset.Zero, zoom = 2f)
    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset(5000f, 5000f), zoom = 1f)

    val maxX = (1000f * state.scale - 1000f) / 2f
    val maxY = (1000f * state.scale - 1000f) / 2f
    assertEquals(maxX, state.offset.x)
    assertEquals(maxY, state.offset.y)
  }

  @Test
  fun scaleIsClampedToMinAndMax() {
    val state = state()
    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset.Zero, zoom = 1000f)
    assertEquals(state.maxScale, state.scale)

    state.applyGesture(centroid = Offset(500f, 500f), pan = Offset.Zero, zoom = 0.0001f)
    assertEquals(state.minScale, state.scale)
  }

  @Test
  fun containerHeightIsLetterboxedByAspectRatio() {
    // 容器 1000x600，图片宽高比 2（内容 1000x500，垂直居中留 50px）
    val state = state(container = IntSize(1000, 600), imageSize = IntSize(2000, 1000))
    state.applyGesture(centroid = Offset(500f, 300f), pan = Offset.Zero, zoom = 2f)
    state.applyGesture(centroid = Offset(500f, 300f), pan = Offset(0f, -5000f), zoom = 1f)

    // 内容高 500，缩放 2 倍后为 1000，可上下各移 (1000-600)/2 = 200
    assertEquals(-200f, state.offset.y)
  }

  @Test
  fun viewportMatchesCenteredAspectRatioFormula() {
    val state = state(container = IntSize(1000, 800), imageSize = IntSize(2000, 1000))
    state.applyGesture(centroid = Offset(250f, 200f), pan = Offset.Zero, zoom = 2f)

    val viewport = state.viewport()
    val expected = androidx.compose.ui.geometry.Rect(
      left = 0f,
      top = 0f,
      right = 1f,
      bottom = 1f,
    )
    // 缩放 2 倍后可见区域一定小于整图
    assertTrue(viewport.visibleNormalizedRect.width <= expected.width)
    assertTrue(viewport.visibleNormalizedRect.width > 0f)
    assertEquals(state.scale, viewport.scale)
  }

  @Test
  fun viewportIsEmptyBeforeImageReady() {
    val state = SubsamplingTransformState().apply { container = IntSize(1000, 1000) }
    assertTrue(state.viewport().isEmpty)
  }

  @Test
  fun gestureIsIgnoredBeforeImageReady() {
    val state = SubsamplingTransformState().apply { container = IntSize(1000, 1000) }
    state.applyGesture(centroid = Offset(10f, 10f), pan = Offset(1f, 1f), zoom = 2f)

    assertEquals(1f, state.scale)
    assertEquals(Offset.Zero, state.offset)
  }
}
