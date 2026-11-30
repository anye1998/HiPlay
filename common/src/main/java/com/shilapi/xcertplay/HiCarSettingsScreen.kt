package com.shilapi.xcertplay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.MonoLine
import com.shilapi.xcertplay.ui.Section
import com.shilapi.xcertplay.hicar.HiCarAudioSettings
import com.shilapi.xcertplay.hicar.HiCarFrameRateMode
import com.shilapi.xcertplay.hicar.HiCarSpeedStatus
import com.shilapi.xcertplay.hicar.HiCarSpeedVolumeSettings
import com.shilapi.xcertplay.hicar.HiCarVideoQuality
import com.shilapi.xcertplay.hicar.HiCarVideoSettings
import com.shilapi.xcertplay.hicar.HiCarVideoSettingsStore
import com.shilapi.xcertplay.hicar.HiCarWindowMode
import com.shilapi.xcertplay.ui.UiSpace
import com.shilapi.xcertplay.ui.frameRateDetail
import com.shilapi.xcertplay.ui.frameRateTitle
import com.shilapi.xcertplay.ui.videoQualityDetail
import com.shilapi.xcertplay.ui.videoQualityTitle
import com.shilapi.xcertplay.ui.windowModeDetail
import com.shilapi.xcertplay.ui.windowModeTitle
import kotlin.math.roundToInt

/**
 * The receiver's settings page.
 *
 * Two things make this page different from the CarPlay-era one it replaces:
 *
 * 1. it is reachable **while the phone is connected** — the entry sits on the session overlay, and
 *    the page is drawn over the running picture instead of replacing the activity, so opening it
 *    does not drop the connection;
 * 2. every change is applied on the spot. The window mode re-lays out the picture around the bars,
 *    and the speed-volume values are pushed into the audio path of the session that is running.
 *
 * The connection and diagnostic blocks are slots: they hold state (the pin, the log) that belongs to
 * the activity, and copying it here would mean two places to keep in step.
 *
 * Every word on screen comes from `res/values/strings.xml`; the numbers come from [UiSpace]. The
 * option names used to live on the enums themselves, which is why one of them reached the log.
 */
@Composable
internal fun HiCarSettingsScreen(
    windowMode: HiCarWindowMode,
    onWindowMode: (HiCarWindowMode) -> Unit,
    /** Whether the session page keeps its status pill and control bar on screen. */
    overlay: Boolean,
    onOverlay: (Boolean) -> Unit,
    /** Whether the hidden overlay's bottom strip may be borrowed from the phone. */
    edge: Boolean,
    onEdge: (Boolean) -> Unit,
    /** Whether a session is running, which decides if re-encoding can be offered at all. */
    inSession: Boolean,
    onReapplyDisplay: () -> Unit,
    speed: HiCarSpeedVolumeSettings,
    onSpeed: (HiCarSpeedVolumeSettings) -> Unit,
    /** Which source is answering right now; empty until a session runs. */
    speedStatus: HiCarSpeedStatus,
    mediaKeys: Boolean,
    onMediaKeys: (Boolean) -> Unit,
    video: HiCarVideoSettings,
    onVideo: (HiCarVideoSettings) -> Unit,
    audio: HiCarAudioSettings,
    onAudio: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
    onClose: () -> Unit,
    connection: @Composable ColumnScope.() -> Unit,
    diagnostics: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = UiSpace.screen, vertical = UiSpace.block),
            verticalArrangement = Arrangement.spacedBy(UiSpace.group),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall)
                Button(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            }
            Text(
                stringResource(R.string.settings_intro),
                style = MaterialTheme.typography.bodySmall,
            )

            Section(stringResource(R.string.section_display))
            for (mode in HiCarWindowMode.values()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onWindowMode(mode) }
                        .padding(vertical = UiSpace.snug),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = windowMode == mode, onClick = { onWindowMode(mode) })
                    Column {
                        Text(windowModeTitle(mode), style = MaterialTheme.typography.bodyLarge)
                        Text(windowModeDetail(mode), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            // The picture fills the window, so this switch is the only thing between the driver and
            // a screen with no way to stop or change anything: the paragraph that explains the
            // bottom edge belongs in the description, not in a callout of its own.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.switch_overlay_title), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.switch_overlay_detail), style = MaterialTheme.typography.bodySmall)
                }
                // Independent of the strip below: both are unit-level settings, changed before the
                // phone connects, and a tuned unit may want neither.
                Switch(checked = overlay, onCheckedChange = onOverlay)
            }
            // The second half of the same decision: a hidden overlay needs a door. When the overlay
            // is pinned there is nothing to call out, so the strip is not the app's at all and the
            // row says so instead of pretending the switch still matters.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.switch_edge_title), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.switch_edge_detail), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = edge, onCheckedChange = onEdge)
            }
            // The one case the switches cannot prevent now that they are independent, said plainly
            // instead of being enforced: nothing on the picture, so Back is the way out.
            if (!overlay && !edge) {
                Text(
                    stringResource(R.string.switch_both_off_note),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(R.string.settings_display_help),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(R.string.settings_video_negotiation_help),
                style = MaterialTheme.typography.bodySmall,
            )
            if (inSession) {
                Button(onClick = onReapplyDisplay) { Text(stringResource(R.string.action_reapply_display)) }
                Text(
                    stringResource(R.string.settings_reapply_warning),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Section(stringResource(R.string.section_video))
            VideoQuality(video = video, onChange = onVideo)

            Section(stringResource(R.string.section_audio))
            SpeedVolume(speed = speed, status = speedStatus, onChange = onSpeed)
            AudioChannels(audio = audio, onChange = onAudio, onPreviewMedia = onPreviewMedia, onPreviewNavigation = onPreviewNavigation)

            Section(stringResource(R.string.section_keys))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.switch_media_keys_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.switch_media_keys_detail),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = mediaKeys, onCheckedChange = onMediaKeys)
            }
            Text(
                stringResource(R.string.switch_media_keys_note),
                style = MaterialTheme.typography.bodySmall,
            )

            Section(stringResource(R.string.section_connection))
            connection()

            Section(stringResource(R.string.section_diagnostics))
            diagnostics()

            Section(stringResource(R.string.section_about))
            Text(
                stringResource(R.string.about_body),
                style = MaterialTheme.typography.bodySmall,
            )
            Box(Modifier.height(UiSpace.block))
        }
    }
}

/**
 * Sharpness and frame rate.
 *
 * Both are answered once, during the RTSP handshake, so unlike everything else on this page they do
 * not take effect until the next connection — which the note under them says, because a setting that
 * silently waits is a setting the driver will press twice.
 */
@Composable
private fun VideoQuality(video: HiCarVideoSettings, onChange: (HiCarVideoSettings) -> Unit) {
    for (quality in HiCarVideoQuality.values()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(video.copy(quality = quality)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = video.quality == quality,
                onClick = { onChange(video.copy(quality = quality)) },
            )
            Column {
                Text(videoQualityTitle(quality), style = MaterialTheme.typography.bodyLarge)
                Text(videoQualityDetail(quality), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text(stringResource(R.string.label_frame_rate), style = MaterialTheme.typography.bodyLarge)
    for (mode in HiCarFrameRateMode.values()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(video.copy(frameRate = mode)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = video.frameRate == mode,
                onClick = { onChange(video.copy(frameRate = mode)) },
            )
            Column {
                Text(frameRateTitle(mode), style = MaterialTheme.typography.bodyMedium)
                Text(frameRateDetail(mode), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text(stringResource(R.string.label_interface_scale), style = MaterialTheme.typography.bodyLarge)
    for (scale in HiCarVideoSettingsStore.INTERFACE_SCALES) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(video.copy(interfaceScale = scale)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = video.interfaceScale == scale,
                onClick = { onChange(video.copy(interfaceScale = scale)) },
            )
            Column {
                Text(interfaceScaleTitle(scale), style = MaterialTheme.typography.bodyMedium)
                Text(interfaceScaleDetail(scale), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text(
        stringResource(R.string.settings_video_help),
        style = MaterialTheme.typography.bodySmall,
    )
}

/** The four choices, in words a driver can act on. */
@Composable
private fun interfaceScaleTitle(scale: Float): String = stringResource(
    when {
        scale < 0.8f -> R.string.interface_scale_smallest
        scale < 1f -> R.string.interface_scale_smaller
        scale > 1f -> R.string.interface_scale_larger
        else -> R.string.interface_scale_standard
    },
)

@Composable
private fun interfaceScaleDetail(scale: Float): String = stringResource(
    when {
        scale < 0.8f -> R.string.interface_scale_detail_smallest
        scale < 1f -> R.string.interface_scale_detail_smaller
        scale > 1f -> R.string.interface_scale_detail_larger
        else -> R.string.interface_scale_detail_standard
    },
)

/**
 * Which head unit channel music and guidance go to.
 *
 * Zero means "let the system pick by usage", which is what the receiver did before and what works on
 * a unit without special channels. A number is a legacy stream type: 3 is music, 5 notification, and
 * 11 and up are vendor additions where a car unit usually puts its own navigation speaker. The
 * preview exists because a number that "works" can still be the same speaker as another number on a
 * unit whose amplifier maps several streams onto one output.
 */
@Composable
private fun AudioChannels(
    audio: HiCarAudioSettings,
    onChange: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
) {
    Text(
        stringResource(R.string.settings_channel_help),
        style = MaterialTheme.typography.bodySmall,
    )
    ChannelRow(
        label = stringResource(R.string.label_music_channel),
        value = audio.mediaStream,
        onChange = { onChange(audio.copy(mediaStream = it)) },
    )
    ChannelRow(
        label = stringResource(R.string.label_navigation_channel),
        value = audio.navigationStream,
        onChange = { onChange(audio.copy(navigationStream = it)) },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
        TextButton(onClick = onPreviewMedia) { Text(stringResource(R.string.action_preview_music)) }
        TextButton(onClick = onPreviewNavigation) { Text(stringResource(R.string.action_preview_navigation)) }
    }
    Text(
        stringResource(R.string.settings_mixing_help),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ChannelRow(label: String, value: Int, onChange: (Int) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.channel_row_value, label, HiCarAudioSettings.label(value)),
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 0f..HiCarAudioSettings.MAX_STREAM.toFloat(),
            // 21 steps: automatic plus the twenty stream numbers a unit might use.
            steps = HiCarAudioSettings.MAX_STREAM - 1,
        )
    }
}

/**
 * Music gain that follows the car's speed.
 *
 * The three numbers are the whole feature: below [HiCarSpeedVolumeSettings.startKmh] nothing is
 * added, the gain rises linearly to [HiCarSpeedVolumeSettings.maxGainDb] at
 * [HiCarSpeedVolumeSettings.fullKmh], and past that it stays there. The gain is applied to the music
 * channel's samples inside the receiver, so neither the head unit's nor the phone's volume is
 * touched — the driver's own volume setting keeps meaning what it says.
 */
@Composable
private fun SpeedVolume(
    speed: HiCarSpeedVolumeSettings,
    status: HiCarSpeedStatus,
    onChange: (HiCarSpeedVolumeSettings) -> Unit,
) {
    // Local state so a slider drag is smooth; every settle writes through to preferences.
    var local by remember(speed) { mutableStateOf(speed) }
    fun apply(next: HiCarSpeedVolumeSettings) {
        local = next
        onChange(next)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.switch_speed_volume_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.switch_speed_volume_detail),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = local.enabled,
            onCheckedChange = { apply(local.copy(enabled = it)) },
        )
    }

    if (!local.enabled) {
        Text(
            stringResource(
                R.string.speed_curve_summary,
                local.startKmh.roundToInt(),
                local.fullKmh.roundToInt(),
                local.maxGainDb.roundToInt(),
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }

    SliderRow(
        label = stringResource(R.string.label_start_speed),
        value = local.startKmh.toFloat(),
        range = HiCarSpeedVolumeSettings.MIN_START_KMH.toFloat()..
            HiCarSpeedVolumeSettings.MAX_START_KMH.toFloat(),
        suffix = "km/h",
        detail = stringResource(R.string.detail_start_speed),
    ) { value ->
        val start = value.roundToInt().toDouble()
        // The ceiling has to stay above the start, or the curve's own check would throw.
        apply(local.copy(startKmh = start, fullKmh = maxOf(local.fullKmh, start + 10.0)))
    }

    SliderRow(
        label = stringResource(R.string.label_full_speed),
        value = local.fullKmh.toFloat(),
        range = HiCarSpeedVolumeSettings.MIN_FULL_KMH.toFloat()..
            HiCarSpeedVolumeSettings.MAX_FULL_KMH.toFloat(),
        suffix = "km/h",
        detail = stringResource(R.string.detail_full_speed),
    ) { value ->
        apply(local.copy(fullKmh = maxOf(value.roundToInt().toDouble(), local.startKmh + 10.0)))
    }

    SliderRow(
        label = stringResource(R.string.label_max_gain),
        value = local.maxGainDb.toFloat(),
        range = 0f..HiCarSpeedVolumeSettings.MAX_GAIN_DB.toFloat(),
        suffix = "dB",
        detail = stringResource(R.string.detail_max_gain),
    ) { value ->
        apply(local.copy(maxGainDb = value.roundToInt().toDouble()))
    }

    Text(stringResource(R.string.label_gain_channels), style = MaterialTheme.typography.bodyLarge)
    GainToggle(
        title = stringResource(R.string.switch_gain_navigation),
        detail = stringResource(R.string.detail_gain_navigation),
        checked = local.navigationGain,
        onChange = { apply(local.copy(navigationGain = it)) },
    )
    GainToggle(
        title = stringResource(R.string.switch_gain_call),
        detail = stringResource(R.string.detail_gain_call),
        checked = local.callGain,
        onChange = { apply(local.copy(callGain = it)) },
    )

    Text(stringResource(R.string.label_current_speed_source), style = MaterialTheme.typography.bodyLarge)
    MonoLine(
        stringResource(
            R.string.speed_now,
            status.speedKmh,
            speedSourceShort(status.source),
            status.gainDb,
        ),
        color = if (status.running) MaterialTheme.colorScheme.primary else Color.Unspecified,
    )
    Text(
        stringResource(R.string.speed_source_vehicle_line, vehicleLine(status, local.source)),
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        stringResource(R.string.speed_source_location_prefix) + when {
            status.locationAvailable -> stringResource(R.string.speed_location_started)
            status.locationError != null -> status.locationError ?: ""
            local.source == HiCarSpeedVolumeSettings.Source.VEHICLE -> stringResource(R.string.speed_location_disabled_vehicle)
            !status.running -> stringResource(R.string.speed_location_disabled)
            else -> stringResource(R.string.speed_location_waiting)
        },
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        stringResource(R.string.settings_speed_source_help),
        style = MaterialTheme.typography.bodySmall,
    )

    Text(stringResource(R.string.label_speed_source), style = MaterialTheme.typography.bodyLarge)
    val sources = listOf(
        HiCarSpeedVolumeSettings.Source.AUTO to stringResource(R.string.speed_source_auto),
        HiCarSpeedVolumeSettings.Source.VEHICLE to stringResource(R.string.speed_source_vehicle),
        HiCarSpeedVolumeSettings.Source.LOCATION to stringResource(R.string.speed_source_location),
    )
    for ((source, label) in sources) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { apply(local.copy(source = source)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = local.source == source, onClick = { apply(local.copy(source = source)) })
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
    Text(
        stringResource(R.string.settings_location_help),
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * One switch for a lane that follows the speed curve.
 *
 * It says what changes when it is on and what the driver loses when it is off; a bare "导航" next to
 * a switch would be read as an on/off for navigation itself.
 */
@Composable
private fun GainToggle(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** What the car-bus half of the status means in one phrase. */
@Composable
private fun vehicleLine(
    status: HiCarSpeedStatus,
    source: HiCarSpeedVolumeSettings.Source,
): String = when {
    source == HiCarSpeedVolumeSettings.Source.LOCATION -> stringResource(R.string.vehicle_disabled_location)
    !status.running -> stringResource(R.string.vehicle_disabled)
    status.vehicleError != null -> stringResource(R.string.vehicle_unavailable_reason, status.vehicleError ?: "")
    status.vehicleAvailable -> stringResource(R.string.vehicle_speed_read)
    else -> stringResource(R.string.vehicle_speed_waiting)
}

/** The source's name on its own, for the sentence above. */
@Composable
private fun speedSourceShort(source: HiCarSpeedStatus.Source): String = stringResource(
    when (source) {
        HiCarSpeedStatus.Source.OFF -> R.string.source_off_short
        HiCarSpeedStatus.Source.VEHICLE -> R.string.source_vehicle_short
        HiCarSpeedStatus.Source.LOCATION -> R.string.source_location_short
        HiCarSpeedStatus.Source.HELD -> R.string.source_held_short
        HiCarSpeedStatus.Source.NONE -> R.string.source_none_short
    },
)

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    suffix: String,
    detail: String,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.slider_row_value, label, value.roundToInt(), suffix),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
        )
        Text(detail, style = MaterialTheme.typography.bodySmall)
    }
}
