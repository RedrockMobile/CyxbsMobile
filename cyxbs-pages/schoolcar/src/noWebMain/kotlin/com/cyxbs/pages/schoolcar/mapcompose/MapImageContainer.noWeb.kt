package com.cyxbs.pages.schoolcar.mapcompose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.toSize
import io.github.tilestream.subsampling.SubsamplingImageSource
import io.github.tilestream.subsampling.gesture.SubsamplingTransformCanvas
import io.github.tilestream.subsampling.gesture.detectSubsamplingGestures
import io.github.tilestream.subsampling.gesture.detectSubsamplingScrollGestures
import kotlinx.coroutines.flow.Flow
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
	val coroutineScope = rememberCoroutineScope()
	val imageSize = mapState.imageSize
	val ratio = mapState.ratio

	SubsamplingTransformCanvas(
		source = source,
		transform = mapState.transform,
		modifier = modifier
			.pointerInput(Unit) {
				detectSubsamplingGestures(
					onTap = {
						onMapEvent(MapEvent.MapClick)
					},
					onDoubleTap = {
						coroutineScope.launch {
							mapState.zoomByPosition(it)
						}
					}
				) { centroid, panDelta, zoom, _, _ ->
					mapState.updateTransform(zoom, panDelta, centroid)
					true
				}
			}
			.pointerInput(Unit) {
				// 桌面端鼠标滚轮与触控板双指滚动
				detectSubsamplingScrollGestures { centroid, zoom ->
					mapState.updateTransform(zoom, Offset.Zero, centroid)
					true
				}
			},
		content = {
			// ==============Marker的列图层================
			val mapScopeImpl = remember(coroutineScope, mapState, imageSize, ratio) {
				MapScopeImpl(mapState, imageSize.toSize(), ratio)
			}
			mapScopeImpl.markerContent()
		}
	)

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
