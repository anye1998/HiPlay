package com.shilapi.xcertplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import com.shilapi.xcertplay.HiCarOverlayEdge
import com.shilapi.xcertplay.hicar.HiCarVideoFit
import com.shilapi.xcertplay.host.R

/**
 * The connected screen: the phone's picture, with the controls that have to stay reachable.
 *
 * The picture is fitted into the space the chosen window mode leaves ([HiCarVideoFit]) and the
 * rest of the screen stays black. Stretching it to fill would both look wrong and put every touch
 * off, because the touch mapping uses the view's own size.
 *
 * [video] is a slot rather than a `TextureView` built here: the surface belongs to the decoder and
 * to the activity's touch mapping, and this file has no business owning either. The slot is only
 * ever sized — never stretched — which is what keeps the touch mapping honest.
 */
@Composable
fun SessionScreen(
    state: SessionUiState,
    onSettings: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onToggleMicrophone: () -> Unit,
    onToggleLog: () -> Unit,
    video: @Composable (Modifier) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        FitVideo(videoAspect = state.videoAspect, modifier = Modifier.fillMaxSize(), video = video)
        // Nothing else is drawn when the overlay is hidden: the picture fills the window, so every
        // pixel of chrome sits on top of something the phone is showing. The way back in is the
        // bottom strip, which belongs to the host's touch mapping rather than to this page.
        if (state.controlsVisible) {
            Text(
                state.status,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(UiSpace.row)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = UiSpace.row, vertical = UiSpace.tight),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(UiSpace.overlay)
                    .background(Color.Black.copy(alpha = 0.45f)),
            ) {
                // The entry the driver needs *during* a connection: the page is an overlay, so the
                // session keeps running while a setting is changed.
                TextButton(onClick = onSettings) { Text(stringResource(R.string.action_settings), color = Color.White) }
                TextButton(onClick = onStop) { Text(stringResource(R.string.action_stop), color = Color.White) }
            }
            if (!state.controlsPinned) {
                // Only the tapped-out case says this: a pinned overlay is the driver's choice and
                // needs no reminder, and the line would otherwise explain something already visible.
                Text(
                    stringResource(R.string.session_overlay_peek),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = (HiCarOverlayEdge.HEIGHT_DP + 6).dp)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = UiSpace.row, vertical = UiSpace.tight),
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(UiSpace.overlay)
                    .background(Color.Black.copy(alpha = 0.45f)),
                verticalArrangement = Arrangement.spacedBy(UiSpace.snug),
            ) {
                if (state.logVisible) {
                    Column(modifier = Modifier.padding(horizontal = UiSpace.row, vertical = UiSpace.tight)) {
                        for (line in state.log.takeLast(UiLogTail.SESSION)) {
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
                Row {
                    // The two keys a phone screen cannot be driven without once it is mirrored: the
                    // system back and home. They go through the same encrypted UIBC channel as
                    // touches.
                    TextButton(onClick = onBack) { Text(stringResource(R.string.action_back), color = Color.White) }
                    TextButton(onClick = onHome) { Text(stringResource(R.string.action_home), color = Color.White) }
                    TextButton(onClick = onToggleMicrophone) {
                        Text(
                            if (state.microphoneEnabled) {
                                stringResource(R.string.session_mic_on)
                            } else {
                                stringResource(R.string.session_mic_off)
                            },
                            color = Color.White,
                        )
                    }
                    TextButton(onClick = onToggleLog) {
                        Text(
                            if (state.logVisible) {
                                stringResource(R.string.action_hide_log)
                            } else {
                                stringResource(R.string.action_log)
                            },
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

/** The picture, sized to the largest rectangle with the stream's own shape that fits. */
@Composable
private fun FitVideo(
    videoAspect: Float,
    modifier: Modifier = Modifier,
    video: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val fit = HiCarVideoFit.fit(
            videoAspect = videoAspect,
            containerWidth = constraints.maxWidth.toFloat(),
            containerHeight = constraints.maxHeight.toFloat(),
        )
        if (!fit.isEmpty) {
            val width = with(LocalDensity.current) { fit.width.toDp() }
            val height = with(LocalDensity.current) { fit.height.toDp() }
            Box(
                modifier = Modifier
                    .width(width)
                    .height(height)
                    .background(Color.Black),
            ) {
                video(Modifier.fillMaxSize())
            }
        }
    }
}
