package com.shilapi.xcertplay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.shilapi.xcertplay.ui.Button
import com.shilapi.xcertplay.ui.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.HiCarCard
import com.shilapi.xcertplay.ui.HiCarIcons
import com.shilapi.xcertplay.ui.MonoLine
import com.shilapi.xcertplay.ui.SectionTitle
import com.shilapi.xcertplay.ui.SegmentedRow
import com.shilapi.xcertplay.ui.SettingRow
import com.shilapi.xcertplay.ui.SettingSwitch
import com.shilapi.xcertplay.ui.UiSize
import com.shilapi.xcertplay.ui.hiCarColors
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
 * The receiver's settings page: a rail of seven panes, and the pane that is open.
 *
 * On a 1066×523 window the old single column was four screens of scrolling, and every visit meant
 * scrolling past six sections to reach the seventh. A rail shows all seven at once; the pane is tall
 * enough for one section, so the driver sees the whole of what they came for.
 *
 * The page is still an **overlay inside the same activity** — never a second activity: that would
 * pause this one and blank the `TextureView` the session is drawing into.
 *
 * It stays stateless with respect to the receiver: values arrive as snapshots, changes leave through
 * callbacks, and the connection and diagnostic blocks are slots because they carry state (the PIN,
 * the log) that belongs to the activity.
 */
enum class SettingsSection(val titleRes: Int) {
    DISPLAY(R.string.section_display),
    VIDEO(R.string.section_video),
    AUDIO(R.string.section_audio),
    KEYS(R.string.section_keys),
    CONNECTION(R.string.section_connection),
    DIAGNOSTICS(R.string.section_diagnostics),
    ABOUT(R.string.section_about),
}

@Composable
internal fun HiCarSettingsScreen(
    section: SettingsSection,
    onSection: (SettingsSection) -> Unit,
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
    // Which pane the speed curve's three sliders are on. Kept here rather than in the activity: it
    // is a place inside the page, not a fact about the receiver.
    var audioDetail by remember { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            SettingsRail(
                section = section,
                onSection = { next ->
                    audioDetail = false
                    onSection(next)
                },
                onClose = onClose,
                modifier = Modifier
                    .width(UiSize.rail)
                    .fillMaxHeight(),
            )
            if (audioDetail) {
                SpeedDetailPane(
                    speed = speed,
                    status = speedStatus,
                    onChange = onSpeed,
                    onBack = { audioDetail = false },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else {
                Pane(
                    section = section,
                    windowMode = windowMode,
                    onWindowMode = onWindowMode,
                    overlay = overlay,
                    onOverlay = onOverlay,
                    edge = edge,
                    onEdge = onEdge,
                    inSession = inSession,
                    onReapplyDisplay = onReapplyDisplay,
                    speed = speed,
                    onSpeed = onSpeed,
                    speedStatus = speedStatus,
                    onOpenSpeedDetail = { audioDetail = true },
                    mediaKeys = mediaKeys,
                    onMediaKeys = onMediaKeys,
                    video = video,
                    onVideo = onVideo,
                    audio = audio,
                    onAudio = onAudio,
                    onPreviewMedia = onPreviewMedia,
                    onPreviewNavigation = onPreviewNavigation,
                    connection = connection,
                    diagnostics = diagnostics,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

/** The seven sections, plus the way out at the bottom. */
@Composable
private fun SettingsRail(
    section: SettingsSection,
    onSection: (SettingsSection) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(UiSpace.block),
        verticalArrangement = Arrangement.spacedBy(UiSpace.snug),
    ) {
        Text(
            stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = UiSpace.tight, vertical = UiSpace.row),
        )
        for (item in SettingsSection.entries) {
            val selected = item == section
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSection(item) }
                    .background(
                        if (selected) hiCarColors.weak else Color.Transparent,
                        androidx.compose.foundation.shape.RoundedCornerShape(UiSize.radiusSmall),
                    )
                    .padding(horizontal = UiSpace.tight, vertical = UiSpace.tight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(item.titleRes),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (selected) hiCarColors.primaryLine else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Box(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClose)
                .padding(horizontal = UiSpace.tight, vertical = UiSpace.tight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(UiSpace.row),
        ) {
            Icon(
                HiCarIcons.back,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.height(18.dp),
            )
            Text(
                stringResource(R.string.action_close),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The pane: a heading, then the section itself, scrolled if it does not fit. */
@Composable
private fun Pane(
    section: SettingsSection,
    windowMode: HiCarWindowMode,
    onWindowMode: (HiCarWindowMode) -> Unit,
    overlay: Boolean,
    onOverlay: (Boolean) -> Unit,
    edge: Boolean,
    onEdge: (Boolean) -> Unit,
    inSession: Boolean,
    onReapplyDisplay: () -> Unit,
    speed: HiCarSpeedVolumeSettings,
    onSpeed: (HiCarSpeedVolumeSettings) -> Unit,
    speedStatus: HiCarSpeedStatus,
    onOpenSpeedDetail: () -> Unit,
    mediaKeys: Boolean,
    onMediaKeys: (Boolean) -> Unit,
    video: HiCarVideoSettings,
    onVideo: (HiCarVideoSettings) -> Unit,
    audio: HiCarAudioSettings,
    onAudio: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
    connection: @Composable ColumnScope.() -> Unit,
    diagnostics: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = UiSpace.screen, vertical = UiSpace.block),
        verticalArrangement = Arrangement.spacedBy(UiSpace.group),
    ) {
        Text(stringResource(section.titleRes), style = MaterialTheme.typography.headlineSmall)
        when (section) {
            SettingsSection.DISPLAY -> DisplayPane(
                windowMode = windowMode,
                onWindowMode = onWindowMode,
                overlay = overlay,
                onOverlay = onOverlay,
                edge = edge,
                onEdge = onEdge,
                inSession = inSession,
                onReapplyDisplay = onReapplyDisplay,
            )

            SettingsSection.VIDEO -> VideoPane(video = video, onChange = onVideo)
            SettingsSection.AUDIO -> AudioPane(
                speed = speed,
                status = speedStatus,
                onSpeed = onSpeed,
                audio = audio,
                onAudio = onAudio,
                onPreviewMedia = onPreviewMedia,
                onPreviewNavigation = onPreviewNavigation,
                onOpenDetail = onOpenSpeedDetail,
            )

            SettingsSection.KEYS -> {
                SettingSwitch(
                    title = stringResource(R.string.switch_media_keys_title),
                    detail = stringResource(R.string.switch_media_keys_detail),
                    checked = mediaKeys,
                    onChange = onMediaKeys,
                )
                Text(
                    stringResource(R.string.switch_media_keys_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSection.CONNECTION -> connection()
            SettingsSection.DIAGNOSTICS -> diagnostics()
            SettingsSection.ABOUT -> Text(
                stringResource(R.string.about_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Where the picture sits, and what is drawn over it while a phone is connected. */
@Composable
private fun DisplayPane(
    windowMode: HiCarWindowMode,
    onWindowMode: (HiCarWindowMode) -> Unit,
    overlay: Boolean,
    onOverlay: (Boolean) -> Unit,
    edge: Boolean,
    onEdge: (Boolean) -> Unit,
    inSession: Boolean,
    onReapplyDisplay: () -> Unit,
) {
    SegmentedRow(
        options = HiCarWindowMode.entries.map { it to windowModeTitle(it) },
        selected = windowMode,
        onSelect = onWindowMode,
    )
    Text(
        windowModeDetail(windowMode),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    HiCarCard(padding = 0.dp) {
        SettingSwitch(
            title = stringResource(R.string.switch_overlay_title),
            detail = stringResource(R.string.switch_overlay_detail),
            checked = overlay,
            onChange = onOverlay,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(UiSize.border)
                .background(hiCarColors.border),
        )
        SettingSwitch(
            title = stringResource(R.string.switch_edge_title),
            detail = stringResource(R.string.switch_edge_detail),
            checked = edge,
            onChange = onEdge,
        )
        if (!overlay && !edge) {
            Text(
                stringResource(R.string.switch_both_off_note),
                modifier = Modifier.padding(horizontal = UiSpace.group, vertical = UiSpace.row),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Text(
        stringResource(R.string.settings_display_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.settings_video_negotiation_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (inSession) {
        Button(onClick = onReapplyDisplay) { Text(stringResource(R.string.action_reapply_display)) }
        Text(
            stringResource(R.string.settings_reapply_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The speed curve at a glance, with the sliders one tap away. */
@Composable
private fun AudioPane(
    speed: HiCarSpeedVolumeSettings,
    status: HiCarSpeedStatus,
    onSpeed: (HiCarSpeedVolumeSettings) -> Unit,
    audio: HiCarAudioSettings,
    onAudio: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    SettingSwitch(
        title = stringResource(R.string.switch_speed_volume_title),
        detail = stringResource(R.string.switch_speed_volume_detail),
        checked = speed.enabled,
        onChange = { onSpeed(speed.copy(enabled = it)) },
    )
    HiCarCard {
        SettingRow(
            title = stringResource(R.string.speed_curve_title),
            detail = stringResource(
                R.string.speed_curve_summary,
                speed.startKmh.roundToInt(),
                speed.fullKmh.roundToInt(),
                speed.maxGainDb.roundToInt(),
            ),
        ) {
            TextButton(onClick = onOpenDetail) { Text(stringResource(R.string.action_detail_settings)) }
        }
        MonoLine(
            stringResource(
                R.string.speed_now,
                status.speedKmh,
                speedSourceShort(status.source),
                status.gainDb,
            ),
        )
    }
    SectionTitle(stringResource(R.string.label_audio_channels))
    AudioChannels(
        audio = audio,
        onChange = onAudio,
        onPreviewMedia = onPreviewMedia,
        onPreviewNavigation = onPreviewNavigation,
    )
}

/** The three sliders, the source and the two gain switches: the page behind 详细设置. */
@Composable
private fun SpeedDetailPane(
    speed: HiCarSpeedVolumeSettings,
    status: HiCarSpeedStatus,
    onChange: (HiCarSpeedVolumeSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = UiSpace.screen, vertical = UiSpace.block),
        verticalArrangement = Arrangement.spacedBy(UiSpace.group),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    HiCarIcons.back,
                    contentDescription = stringResource(R.string.action_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(stringResource(R.string.speed_detail_title), style = MaterialTheme.typography.headlineSmall)
        }
        SpeedVolume(speed = speed, status = status, onChange = onChange)
    }
}

/** Sharpness, frame rate and interface size, each a single row of choices. */
@Composable
private fun VideoPane(video: HiCarVideoSettings, onChange: (HiCarVideoSettings) -> Unit) {
    SectionTitle(stringResource(R.string.label_video_quality))
    SegmentedRow(
        options = HiCarVideoQuality.entries.map { it to videoQualityTitle(it) },
        selected = video.quality,
        onSelect = { onChange(video.copy(quality = it)) },
    )
    Text(
        videoQualityDetail(video.quality),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SectionTitle(stringResource(R.string.label_frame_rate))
    SegmentedRow(
        options = HiCarFrameRateMode.entries.map { it to frameRateTitle(it) },
        selected = video.frameRate,
        onSelect = { onChange(video.copy(frameRate = it)) },
    )
    Text(
        frameRateDetail(video.frameRate),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SectionTitle(stringResource(R.string.label_interface_scale))
    SegmentedRow(
        options = HiCarVideoSettingsStore.INTERFACE_SCALES.map { it to interfaceScaleTitle(it) },
        selected = video.interfaceScale,
        onSelect = { onChange(video.copy(interfaceScale = it)) },
    )
    Text(
        interfaceScaleDetail(video.interfaceScale),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.settings_video_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
