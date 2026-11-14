package com.cyxbs.pages.schoolcar.mapcompose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.toSize
import com.cyxbs.components.view.subsampling.SubsamplingCanvas
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import com.cyxbs.components.view.subsampling.SubsamplingViewport
import com.cyxbs.components.view.subsampling.rememberSubsamplingState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
actual fun MapImageContainer(
	modifier: Modifier,
	source: SubsamplingImageSource?,
	mapState: MapState,
	cameraEventFlow: Flow<CameraEvent>,
	onMapEvent: (MapEvent) -> Unit,
	markerContent: @Composable MapScope.() -> Unit
) {
	// 图片宽高比要等解码器就绪后才可知，用持有者让视口换算读到最新值而不触发重组
	val ratioHolder = remember { mutableStateOf(0f) }
	val state = rememberSubsamplingState(
		source = source,
		viewport = {
			val ratio = ratioHolder.value
			if (ratio > 0f) {
				SubsamplingViewport.fromCenteredAspectRatio(
					containerSize = mapState.container,
					imageAspectRatio = ratio,
					scale = mapState.scale,
					offset = mapState.offset
				)
			} else {
				SubsamplingViewport.Empty
			}
		}
	)
	val imageSize = state.intrinsicSize
	val ratio = if (imageSize.width > 0 && imageSize.height > 0) {
		imageSize.width.toFloat() / imageSize.height.toFloat()
	} else {
		0f
	}
	SideEffect {
		ratioHolder.value = ratio
	}
	if (ratio <= 0f) return

	val coroutineScope = rememberCoroutineScope()

	val gestureChannel = remember {
		Channel<GestureParams>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
	}

	Box(
		modifier = modifier
			.onSizeChanged {
				mapState.container = it
			}
			.pointerInput(Unit) {
				detectTransformGestures(
					onTap = {
						onMapEvent(MapEvent.MapClick)
					},
					onDoubleTap = {
						coroutineScope.launch {
							mapState.zoomByPosition(it)
						}
					},
					onGesture = { centroid, panDelta, zoom, _, _ ->
						gestureChannel.trySend(GestureParams(centroid, panDelta, zoom))
						true
					})
			}
			.pointerInput(Unit) {
				detectMouseScrollTransformGestures { centroid, zoom ->
					gestureChannel.trySend(GestureParams(centroid, Offset.Zero, zoom))
					true
				}
			}
	) {

		//=============地图渲染层级===============
		Box(
			modifier = Modifier
				.align(Alignment.Center)
				.graphicsLayer {
					translationX = mapState.offset.x
					translationY = mapState.offset.y
					scaleX = mapState.scale
					scaleY = mapState.scale
					transformOrigin = TransformOrigin.Center
				}
				.fillMaxWidth()
				.aspectRatio(ratio)
		) {
			SubsamplingCanvas(state = state)

			// ==============Marker的列图层================
			val mapScopeImpl =
				remember(coroutineScope, mapState, imageSize, ratio) {
					MapScopeImpl(mapState, imageSize.toSize(), ratio)
				}
			mapScopeImpl.markerContent()
		}

	}
	LaunchedEffect(imageSize) {
		mapState.ratio = ratio
		mapState.imageSize = imageSize
	}

	// 处理手势对地图的移动
	LaunchedEffect(gestureChannel) {
		while (isActive) {
			val params = gestureChannel.receive()
			mapState.updateTransform(params.zoom, params.panDelta, params.centroid)
		}
	}

	LaunchedEffect(imageSize) {
		cameraEventFlow.collect {
			when (it) {
				is CameraEvent.Focus -> {
					mapState.focusOnImagePoint(it.x, it.y, it.zoom)
				}

				CameraEvent.ZoomExpand -> {
					mapState.zoomExpand()
				}

				CameraEvent.ZoomOut -> {
					mapState.zoomOut()
				}

				CameraEvent.Recover -> {
					mapState.cameraRecover()
				}
			}
		}
	}
}
