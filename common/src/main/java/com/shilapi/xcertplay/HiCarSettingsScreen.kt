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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.CardDivider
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
import com.shilapi.xcertplay.hicar.HiCarSpeedProbe
import com.shilapi.xcertplay.hicar.HiCarSpeedStatus
import com.shilapi.xcertplay.hicar.HiCarSpeedVolumeSettings
import com.shilapi.xcertplay.hicar.HiCarVideoQuality
import com.shilapi.xcertplay.hicar.HiCarVideoSettings
import com.shilapi.xcertplay.hicar.HiCarVideoSettingsStore
import com.shilapi.xcertplay.hicar.HiCarWindowMode
import com.shilapi.xcertplay.hud.BydAdbAccess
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
    /** Whether the phone may ask this unit for its microphone; also on the session bar. */
    microphone: Boolean,
    onMicrophone: (Boolean) -> Unit,
    video: HiCarVideoSettings,
    onVideo: (HiCarVideoSettings) -> Unit,
    audio: HiCarAudioSettings,
    onAudio: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
    onClose: () -> Unit,
    /** The installed build, for the About pane; read from the package, not from a constant. */
    version: String,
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
                    inSession = inSession,
                    onChange = onSpeed,
                    onBack = { audioDetail = false },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else {
                Pane(
                    section = section,
                    version = version,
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
                    microphone = microphone,
                    onMicrophone = onMicrophone,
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
    version: String,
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
    microphone: Boolean,
    onMicrophone: (Boolean) -> Unit,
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
                inSession = inSession,
                onSpeed = onSpeed,
                audio = audio,
                onAudio = onAudio,
                onPreviewMedia = onPreviewMedia,
                onPreviewNavigation = onPreviewNavigation,
                onOpenDetail = onOpenSpeedDetail,
                microphone = microphone,
                onMicrophone = onMicrophone,
            )

            SettingsSection.KEYS -> {
                HiCarCard(padding = 0.dp) {
                    SettingSwitch(
                        title = stringResource(R.string.switch_media_keys_title),
                        detail = stringResource(R.string.switch_media_keys_detail),
                        checked = mediaKeys,
                        onChange = onMediaKeys,
                    )
                }
                Text(
                    stringResource(R.string.switch_media_keys_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsSection.CONNECTION -> connection()
            SettingsSection.DIAGNOSTICS -> diagnostics()
            SettingsSection.ABOUT -> AboutPane(version = version)
        }
    }
}

/**
 * The one page that says what this build is.
 *
 * The version is read from the installed package rather than a build constant, so a report quoted
 * from this screen names the APK that is actually on the unit — which is the first thing anybody
 * asks about a "it does not work" report.
 */
@Composable
private fun AboutPane(version: String) {
    HiCarCard(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.about_pitch),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        stringResource(R.string.about_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.about_license),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
        CardDivider()
        SettingSwitch(
            title = stringResource(R.string.switch_edge_title),
            detail = stringResource(R.string.switch_edge_detail),
            checked = edge,
            onChange = onEdge,
        )
        if (!overlay && !edge) {
            CardDivider()
            // Same left edge and the same 12 dp above and below as a switch row, so the warning
            // reads as part of the card rather than as text squeezed against its border.
            Text(
                stringResource(R.string.switch_both_off_note),
                modifier = Modifier.padding(horizontal = UiSpace.group, vertical = UiSpace.tight),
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
    inSession: Boolean,
    onSpeed: (HiCarSpeedVolumeSettings) -> Unit,
    audio: HiCarAudioSettings,
    onAudio: (HiCarAudioSettings) -> Unit,
    onPreviewMedia: () -> Unit,
    onPreviewNavigation: () -> Unit,
    onOpenDetail: () -> Unit,
    microphone: Boolean,
    onMicrophone: (Boolean) -> Unit,
) {
    HiCarCard(padding = 0.dp) {
        SettingSwitch(
            title = stringResource(R.string.switch_speed_volume_title),
            detail = stringResource(R.string.switch_speed_volume_detail),
            checked = speed.enabled,
            onChange = { onSpeed(speed.copy(enabled = it)) },
        )
        CardDivider()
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
        CardDivider()
        // Which lanes the curve touches is a setting of its own, one tap down — it was invisible
        // here before, so a driver reading this page had no way to learn that guidance and calls
        // can be left out of the boost.
        SettingRow(
            title = stringResource(R.string.label_gain_channels),
            detail = speedLanes(speed),
        ) {}
    }
    if (status.running) {
        MonoLine(
            stringResource(
                R.string.speed_now,
                status.speedKmh,
                speedSourceShort(status.source),
                status.gainDb,
            ),
        )
    } else {
        // The detail page was given this sentence in 1.1.3; this summary kept drawing
        // `0 km/h，来源 无` out of a session, which is the very reading that looked like a fault.
        Text(
            stringResource(
                if (inSession) R.string.speed_status_idle_in_session
                else R.string.speed_status_idle_no_session,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // The one volume this app owns. It sits above the channels because it is the answer to the
    // complaint that brought the driver to this page — the unit's knob at its lowest notch is still
    // too loud — while a channel number is a question only a curious driver asks.
    SectionTitle(stringResource(R.string.label_output_levels))
    OutputLevels(audio = audio, onChange = onAudio)
    SectionTitle(stringResource(R.string.label_audio_channels))
    AudioChannels(
        audio = audio,
        onChange = onAudio,
        onPreviewMedia = onPreviewMedia,
        onPreviewNavigation = onPreviewNavigation,
    )
    // The session bar's microphone button only exists while the overlay is out, which it is not by
    // default. Without this row the switch was unreachable on a unit that runs with the overlay off.
    SectionTitle(stringResource(R.string.label_microphone))
    HiCarCard(padding = 0.dp) {
        SettingSwitch(
            title = stringResource(R.string.switch_microphone_title),
            detail = stringResource(R.string.switch_microphone_detail),
            checked = microphone,
            onChange = onMicrophone,
        )
    }
    Text(
        stringResource(R.string.switch_microphone_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Music always follows; guidance and calls are the two the driver may leave at their own level. */
@Composable
private fun speedLanes(speed: HiCarSpeedVolumeSettings): String {
    val lanes = buildList {
        add(stringResource(R.string.lane_music))
        if (speed.navigationGain) add(stringResource(R.string.switch_gain_navigation))
        if (speed.callGain) add(stringResource(R.string.switch_gain_call))
    }
    if (lanes.size == 1) return stringResource(R.string.lane_music_only)
    return lanes.joinToString(stringResource(R.string.lane_separator))
}

/** The three sliders, the source and the two gain switches: the page behind 详细设置. */
@Composable
internal fun SpeedDetailPane(
    speed: HiCarSpeedVolumeSettings,
    status: HiCarSpeedStatus,
    /** Whether a session is running: the reading only exists inside one, so the card says which. */
    inSession: Boolean,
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
        // Everything below is editable whether or not the curve is switched on: the master switch
        // lives one page up, and hiding the lanes behind it is what made "no guidance option here"
        // a fair reading of this page. A driver tunes the curve before turning it on.
        if (!speed.enabled) {
            Text(
                stringResource(R.string.speed_detail_inactive_note),
                style = MaterialTheme.typography.bodySmall,
                color = hiCarColors.warn,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(UiSpace.group),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                SpeedCurve(speed = speed, onChange = onChange)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(UiSpace.group),
            ) {
                SectionTitle(stringResource(R.string.label_speed_source))
                SegmentedRow(
                    options = HiCarSpeedVolumeSettings.Source.entries.map { it to speedSourceTitle(it) },
                    selected = speed.source,
                    onSelect = { onChange(speed.copy(source = it)) },
                )
                HiCarCard(padding = 0.dp) {
                    SettingSwitch(
                        title = stringResource(R.string.switch_gain_navigation),
                        detail = stringResource(R.string.detail_gain_navigation),
                        checked = speed.navigationGain,
                        onChange = { onChange(speed.copy(navigationGain = it)) },
                    )
                    CardDivider()
                    SettingSwitch(
                        title = stringResource(R.string.switch_gain_call),
                        detail = stringResource(R.string.detail_gain_call),
                        checked = speed.callGain,
                        onChange = { onChange(speed.copy(callGain = it)) },
                    )
                }
                SpeedStatusCard(status = status, source = speed.source, inSession = inSession)
                SpeedProbeCard()
            }
        }
        Text(
            stringResource(R.string.settings_speed_source_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_location_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The three numbers, in the order they shape the curve. */
@Composable
private fun SpeedCurve(speed: HiCarSpeedVolumeSettings, onChange: (HiCarSpeedVolumeSettings) -> Unit) {
    // Local state so a slider drag is smooth; every settle writes through to preferences.
    var local by remember(speed) { mutableStateOf(speed) }
    fun apply(next: HiCarSpeedVolumeSettings) {
        local = next
        onChange(next)
    }

    HiCarCard {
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
    }
}

/**
 * What the curve is doing right now, and why.
 *
 * The reading first, because it is the only line that changes; the two sentences under it say which
 * half of the source is answering, which is what a driver checks when the volume "does not follow".
 */
@Composable
private fun SpeedStatusCard(
    status: HiCarSpeedStatus,
    source: HiCarSpeedVolumeSettings.Source,
    inSession: Boolean,
) {
    HiCarCard {
        if (!status.running) {
            // "来源 无" out of a session used to be all this card said, and it read as a fault: the
            // reading only exists inside a session, where the monitor starts with the audio path.
            // Say which of the two silences this is instead of printing a zero.
            Text(
                stringResource(
                    if (inSession) R.string.speed_status_idle_in_session
                    else R.string.speed_status_idle_no_session,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@HiCarCard
        }
        MonoLine(
            stringResource(
                R.string.speed_now,
                status.speedKmh,
                speedSourceShort(status.source),
                status.gainDb,
            ),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.speed_source_vehicle_line, vehicleLine(status, source)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.speed_source_location_prefix) + when {
                status.locationAvailable -> stringResource(R.string.speed_location_started)
                status.locationError != null -> status.locationError ?: ""
                source == HiCarSpeedVolumeSettings.Source.VEHICLE ->
                    stringResource(R.string.speed_location_disabled_vehicle)
                else -> stringResource(R.string.speed_location_waiting)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One-shot read of both speed sources, for a parked car with no session.
 *
 * The live card above only exists inside a session, which is exactly when nobody is checking
 * whether adb, the bus or the GPS works. This button answers that without connecting a phone: it
 * reads the wheel-speed channel once and waits one window for a location fix, applies no gain, and
 * writes nothing.
 */
@Composable
private fun SpeedProbeCard() {
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<HiCarSpeedProbe.Result?>(null) }
    var probe by remember { mutableStateOf<AutoCloseable?>(null) }
    // Walking away mid-probe must not leave the location listener and the adb poll behind.
    DisposableEffect(Unit) {
        onDispose {
            runCatching { probe?.close() }
            probe = null
        }
    }
    HiCarCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(UiSpace.group),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.speed_probe_title),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.speed_probe_hint, HiCarSpeedProbe.WINDOW_MILLIS / 1_000),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                enabled = !running,
                onClick = {
                    running = true
                    result = null
                    probe = HiCarSpeedProbe.run(context) { next ->
                        running = false
                        result = next
                        probe = null
                    }
                },
            ) {
                Text(stringResource(if (running) R.string.speed_probe_running else R.string.speed_probe_button))
            }
        }
        result?.let { SpeedProbeLines(it) }
    }
}

/** The probe's two lines; separate from the card so the format strings are drawn in a test. */
@Composable
internal fun SpeedProbeLines(result: HiCarSpeedProbe.Result) {
    // Copied out of the data class first: it lives in another module, so the compiler will not smart
    // cast its properties inside the `when` conditions below.
    val blocked = result.blocked
    val kmh = result.vehicleKmh
    val bus = result.bus
    val vehicle = when {
        blocked != null -> stringResource(R.string.speed_probe_blocked, blocked)
        kmh != null -> stringResource(R.string.speed_probe_vehicle_kmh, kmh, busWord(bus))
        bus != null -> stringResource(R.string.speed_probe_vehicle_none, busWord(bus))
        else -> stringResource(R.string.speed_probe_vehicle_unknown)
    }
    Text(
        vehicle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
    val fixKmh = result.locationKmh
    val location = when (result.location) {
        HiCarSpeedProbe.Result.Location.STARTED -> if (fixKmh != null) {
            stringResource(R.string.speed_probe_location_kmh, fixKmh)
        } else {
            stringResource(
                R.string.speed_probe_location_no_fix,
                (result.millis / 1_000).toInt(),
            )
        }
        HiCarSpeedProbe.Result.Location.NO_PERMISSION ->
            stringResource(R.string.speed_probe_location_no_permission)
        HiCarSpeedProbe.Result.Location.NO_PROVIDER ->
            stringResource(R.string.speed_probe_location_no_provider)
        HiCarSpeedProbe.Result.Location.NOT_STARTED ->
            stringResource(R.string.speed_probe_location_not_started)
    }
    Text(
        stringResource(R.string.speed_probe_location, location),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
 * The two output levels: the only volume this receiver owns.
 *
 * It exists because the head unit's own volume knob is coarse and shared with everything else — its
 * lowest notch is still too loud in this cabin — and because a nav prompt and music want different
 * levels on a unit whose navigation speaker is louder than its door speakers. Both sliders scale the
 * samples this app writes, on top of the phone's level and under the speed curve, so nothing outside
 * the receiver is touched and a change is audible immediately, mid-session.
 */
@Composable
private fun OutputLevels(audio: HiCarAudioSettings, onChange: (HiCarAudioSettings) -> Unit) {
    // One card with a divider, not two cards: the two levels are read as a pair, and the divider is
    // what stops the first row's explanation from looking like the second row's heading.
    HiCarCard(padding = 0.dp) {
        LevelRow(
            label = stringResource(R.string.label_music_level),
            value = audio.mediaLevel,
            detail = stringResource(R.string.detail_music_level),
            onChange = { onChange(audio.copy(mediaLevel = it)) },
            modifier = Modifier.padding(horizontal = UiSpace.group, vertical = UiSpace.tight),
        )
        CardDivider()
        LevelRow(
            label = stringResource(R.string.label_navigation_level),
            value = audio.navigationLevel,
            detail = stringResource(R.string.detail_navigation_level),
            onChange = { onChange(audio.copy(navigationLevel = it)) },
            modifier = Modifier.padding(horizontal = UiSpace.group, vertical = UiSpace.tight),
        )
    }
    Text(
        stringResource(R.string.settings_output_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One lane's level: the percentage the driver set, what it means in dB, and the slider. */
@Composable
private fun LevelRow(
    label: String,
    value: Int,
    detail: String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        val summary = when {
            value <= HiCarAudioSettings.MIN_LEVEL -> stringResource(R.string.level_row_muted, label)
            value >= HiCarAudioSettings.FULL_LEVEL -> stringResource(R.string.level_row_full, label, value)
            else -> stringResource(
                R.string.level_row_value,
                label,
                value,
                stringResource(
                    R.string.level_db_value,
                    HiCarAudioSettings.levelDb(value).toFloat(),
                ),
            )
        }
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(HiCarAudioSettings.snapLevel(it)) },
            valueRange = HiCarAudioSettings.MIN_LEVEL.toFloat()..HiCarAudioSettings.FULL_LEVEL.toFloat(),
            // The step is applied in `snapLevel` rather than with `steps =`: tick marks across this
            // pane read like a ruler, and the percentage is already printed above the slider.
        )
        Text(detail, style = MaterialTheme.typography.bodySmall)
    }
}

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
            // Continuous rather than ticked: twenty-one tick marks across the pane looked like a
            // ruler, and the value is in the line above anyway. The rounding still lands on whole
            // stream numbers.
        )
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
    // "等待轮速" on its own cannot say whether to grant adb or to stop looking at the car bus; the
    // handshake result can.
    status.vehicleBus != null -> stringResource(R.string.vehicle_speed_waiting_bus, busWord(status.vehicleBus))
    else -> stringResource(R.string.vehicle_speed_waiting)
}

/** The adb handshake behind the car-bus read, in the three words a driver can act on. */
@Composable
private fun busWord(state: BydAdbAccess.State?): String = stringResource(
    when (state) {
        BydAdbAccess.State.READY -> R.string.speed_bus_ready
        BydAdbAccess.State.NOT_APPROVED -> R.string.speed_bus_not_approved
        BydAdbAccess.State.ADB_OFF -> R.string.speed_bus_off
        BydAdbAccess.State.PAIRING_ONLY -> R.string.speed_bus_pairing_only
        null -> R.string.speed_bus_unknown
    },
)

/** The three choices of where the speed comes from, in the order the page offers them. */
@Composable
private fun speedSourceTitle(source: HiCarSpeedVolumeSettings.Source): String = stringResource(
    when (source) {
        HiCarSpeedVolumeSettings.Source.AUTO -> R.string.source_auto_short
        HiCarSpeedVolumeSettings.Source.VEHICLE -> R.string.source_vehicle_short
        HiCarSpeedVolumeSettings.Source.LOCATION -> R.string.source_location_short
    },
)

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
