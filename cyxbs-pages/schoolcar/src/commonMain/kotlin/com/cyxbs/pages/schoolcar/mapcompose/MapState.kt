package com.cyxbs.pages.schoolcar.mapcompose

import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.cyxbs.components.view.subsampling.gesture.SubsamplingTransformState

/**
 * description ： 地图的状态
 * author : HI-IR
 * email : qq2420226433@outlook.com
 * date : 2026/3/18 15:40
 */

@Stable
class MapState(
	private val initialScale: Float = 2.3f,
	private val initialOffset: Offset = Offset.Zero,
	initialContainer: IntSize = IntSize.Zero,
) {
	/** 平移缩放的几何与动画由公共组件承担，这里只保留校车地图的业务逻辑 */
	val transform = SubsamplingTransformState(
		initialScale = initialScale,
		initialOffset = initialOffset,
		minScale = 2.2f,
		maxScale = 10f,
		animationDurationMillis = 500,
	).apply { container = initialContainer }

	// 地图的大小
	var container: IntSize
		get() = transform.container
		set(value) {
			transform.container = value
		}

	// 这个center既是地图组件的中心点，因为给图片Box设置了Center的对齐，所以这个center也是地图图片Box的中心
	val center: Offset get() = transform.center

	// 地图图片的相关数据信息，解码就绪后由 SubsamplingTransformCanvas 回写
	val imageSize: IntSize get() = transform.imageSize
	val ratio: Float get() = transform.imageAspectRatio

	// 摄像头视角状态
	val scale get() = transform.scale

	// 基于图片中心点的偏移
	val offset get() = transform.offset

	// 更新手势移动平移
	fun updateTransform(
		zoomFactor: Float,
		panDelta: Offset,
		centroid: Offset,
	) {
		transform.applyGesture(centroid = centroid, pan = panDelta, zoom = zoomFactor)
	}

	/**
	 * 以动画的方式移动摄像头
	 */
	private suspend fun animateCamera(targetScale: Float, targetOffset: Offset) {
		transform.animateTo(targetScale, targetOffset)
	}

	/**
	 * 以目前显示屏幕中心为原点缩放
	 */
	private suspend fun animateScale(targetScale: Float) {
		val finalScale = transform.coerceScale(targetScale)
		val scaleRatio = finalScale / scale
		val newOffset = offset * scaleRatio
		val finalOffset = transform.clampOffset(newOffset, finalScale)
		animateCamera(finalScale, finalOffset)
	}

	/**
	 * 聚焦到原图上的某个像素点
	 * @param px 原图 X 坐标
	 * @param py 原图 Y 坐标
	 * @param targetScale 聚焦时的目标缩放倍数
	 */
	suspend fun focusOnImagePoint(
		px: Float,
		py: Float,
		targetScale: Float = scale,
	) {
		val containerWidth = container.width.toFloat()
		if (containerWidth <= 0f) return
		// 归一化寻找在图片Box上的坐标
		val u = px / imageSize.width
		val v = py / imageSize.height

		val imageBoxHeight = containerWidth / ratio

		// 因为平移的中心点是Center
		val relX = (u - 0.5f) * containerWidth
		val relY = (v - 0.5f) * imageBoxHeight

		val newScale = transform.coerceScale(targetScale)

		val targetOffset = Offset(
			x = -(relX * newScale),
			y = -(relY * newScale)
		)
		animateCamera(newScale, transform.clampOffset(targetOffset, newScale))
	}

	/**
	 * 按照屏幕点击位置放大
	 */
	suspend fun zoomByPosition(position: Offset) {
		val relativePosition = center - position
		// 加入新的缩放前，把该点放到屏幕中心应该走的偏移量
		val shouldOffset = offset + relativePosition

		val newScale = transform.coerceScale(scale + 1.5f)
		val scaleRatio = newScale / scale
		val targetOffset = shouldOffset * scaleRatio
		animateCamera(newScale, transform.clampOffset(targetOffset, newScale))
	}

	// 放大
	suspend fun zoomExpand() {
		animateScale(scale + 1.5f)
	}

	// 缩小
	suspend fun zoomOut() {
		animateScale(scale - 1.5f)
	}

	// 摄像头恢复
	suspend fun cameraRecover() {
		animateCamera(initialScale, initialOffset)
	}
}
