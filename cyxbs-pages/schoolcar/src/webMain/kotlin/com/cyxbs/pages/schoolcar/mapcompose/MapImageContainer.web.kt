package com.cyxbs.pages.schoolcar.mapcompose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import com.cyxbs.components.view.subsampling.SubsamplingImageSource
import kotlinx.coroutines.flow.Flow

@Composable
actual fun MapImageContainer(
	modifier: Modifier,
	source: SubsamplingImageSource?,
	mapState: MapState,
	cameraEventFlow: Flow<CameraEvent>,
	onMapEvent: (MapEvent) -> Unit,
	markerContent: @Composable MapScope.() -> Unit
) {
}