package com.shilapi.xcertplay.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.shilapi.xcertplay.HiCarOverlayEdge
import com.shilapi.xcertplay.hicar.HiCarVideoFit
import com.shilapi.xcertplay.host.R

/**
 * The connected screen: the phone's picture, with as little chrome over it as possible.
 *
 * The picture fills the window on this unit, so every overlay pixel covers something the phone is
 * showing. The controls are therefore a 32 dp pill, two 44 dp icon buttons and one 44 dp strip — all
 * on a 62% black scrim, square corners, no blur and no gradient: one more layer to blend, and at
 * night a soft edge is glare.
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
    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        FitVideo(videoAspect = state.videoAspect, modifier = Modifier.fillMaxSize(), video = video)
        if (state.controlsVisible) {
            StatusPill(
                text = state.status,
                dot = hiCarColors.ok,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(UiSpace.overlay),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(UiSpace.overlay),
                horizontalArrangement = Arrangement.spacedBy(UiSpace.row),
            ) {
                OverlayIconButton(HiCarIcons.settings, stringResource(R.string.action_settings), onSettings)
                OverlayIconButton(HiCarIcons.stop, stringResource(R.string.action_stop), onStop)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(UiSpace.overlay),
                verticalArrangement = Arrangement.spacedBy(UiSpace.row),
            ) {
                if (state.logVisible) {
                    Surface(color = hiCarColors.scrim, shape = RoundedCornerShape(UiSize.radiusSmall)) {
                        Column(modifier = Modifier.padding(UiSpace.tight)) {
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
                }
                Surface(
                    color = hiCarColors.scrim,
                    shape = RoundedCornerShape(UiSize.radiusSmall),
                    border = BorderStroke(UiSize.border, Color.White.copy(alpha = 0.10f)),
                ) {
                    Row(
                        modifier = Modifier.height(UiSize.controlBar),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The two keys a mirrored phone cannot be driven without: system back and
                        // home. They go through the same encrypted UIBC channel as touches.
                        OverlayBarButton(HiCarIcons.back, stringResource(R.string.action_back), onBack)
                        OverlayBarButton(HiCarIcons.home, stringResource(R.string.action_home), onHome)
                        OverlayBarButton(
                            HiCarIcons.mic,
                            if (state.microphoneEnabled) {
                                stringResource(R.string.session_mic_on)
                            } else {
                                stringResource(R.string.session_mic_off)
                            },
                            onToggleMicrophone,
                            active = state.microphoneEnabled,
                        )
                        OverlayBarButton(
                            HiCarIcons.log,
                            if (state.logVisible) {
                                stringResource(R.string.action_hide_log)
                            } else {
                                stringResource(R.string.action_log)
                            },
                            onToggleLog,
                            active = state.logVisible,
                        )
                    }
                }
            }
            if (!state.controlsPinned) {
                // Only the tapped-out case says this: a pinned overlay is the driver's own choice
                // and needs no reminder, and the line would explain something already on screen.
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = (HiCarOverlayEdge.HEIGHT_DP + 8).dp),
                    color = hiCarColors.scrim,
                    shape = RoundedCornerShape(UiSize.radiusSmall),
                ) {
                    Text(
                        stringResource(R.string.session_overlay_peek),
                        modifier = Modifier.padding(horizontal = UiSpace.tight, vertical = UiSpace.snug),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
}

/** A square icon button on the picture: no label, so the glyph has to be an obvious one. */
@Composable
private fun OverlayIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .size(UiSize.iconButton)
            .clickable(onClick = onClick),
        color = hiCarColors.scrim,
        shape = RoundedCornerShape(UiSize.radiusSmall),
        border = BorderStroke(UiSize.border, Color.White.copy(alpha = 0.10f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

/** One entry of the control strip: icon and word, because a car is not a place for guessing. */
@Composable
private fun OverlayBarButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    Row(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = UiSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(UiSpace.snug),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (active) hiCarColors.ok else Color.White,
            modifier = Modifier.size(18.dp),
        )
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color.White)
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
