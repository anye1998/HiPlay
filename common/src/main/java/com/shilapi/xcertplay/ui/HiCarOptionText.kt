package com.shilapi.xcertplay.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.hicar.HiCarFrameRateMode
import com.shilapi.xcertplay.hicar.HiCarVideoQuality
import com.shilapi.xcertplay.hicar.HiCarWindowMode

/**
 * What each stored option is called on screen.
 *
 * These strings used to live on the enums themselves (`HiCarWindowMode.title`, …), which put
 * Simplified Chinese copy inside the protocol module — and made one of them print into the English
 * log line (`display: window mode fullscreen (全屏显示)`). The enums keep only what the protocol and
 * preferences need; the words a driver reads live here, next to the other resources.
 */
@Composable
internal fun windowModeTitle(mode: HiCarWindowMode): String = stringResource(
    when (mode) {
        HiCarWindowMode.FULLSCREEN -> R.string.window_fullscreen_title
        HiCarWindowMode.STATUS_BAR -> R.string.window_status_bar_title
        HiCarWindowMode.STATUS_BAR_AND_NAVIGATION -> R.string.window_status_bar_nav_title
    },
)

@Composable
internal fun windowModeDetail(mode: HiCarWindowMode): String = stringResource(
    when (mode) {
        HiCarWindowMode.FULLSCREEN -> R.string.window_fullscreen_detail
        HiCarWindowMode.STATUS_BAR -> R.string.window_status_bar_detail
        HiCarWindowMode.STATUS_BAR_AND_NAVIGATION -> R.string.window_status_bar_nav_detail
    },
)

@Composable
internal fun videoQualityTitle(quality: HiCarVideoQuality): String = stringResource(
    when (quality) {
        HiCarVideoQuality.SMOOTH -> R.string.quality_smooth_title
        HiCarVideoQuality.BALANCED -> R.string.quality_balanced_title
        HiCarVideoQuality.SHARP -> R.string.quality_sharp_title
    },
)

@Composable
internal fun videoQualityDetail(quality: HiCarVideoQuality): String = stringResource(
    when (quality) {
        HiCarVideoQuality.SMOOTH -> R.string.quality_smooth_detail
        HiCarVideoQuality.BALANCED -> R.string.quality_balanced_detail
        HiCarVideoQuality.SHARP -> R.string.quality_sharp_detail
    },
)

@Composable
internal fun frameRateTitle(mode: HiCarFrameRateMode): String = stringResource(
    when (mode) {
        HiCarFrameRateMode.FOLLOW_DISPLAY -> R.string.rate_display_title
        HiCarFrameRateMode.FPS_30 -> R.string.rate_30_title
        HiCarFrameRateMode.FPS_60 -> R.string.rate_60_title
    },
)

@Composable
internal fun frameRateDetail(mode: HiCarFrameRateMode): String = stringResource(
    when (mode) {
        HiCarFrameRateMode.FOLLOW_DISPLAY -> R.string.rate_display_detail
        HiCarFrameRateMode.FPS_30 -> R.string.rate_30_detail
        HiCarFrameRateMode.FPS_60 -> R.string.rate_60_detail
    },
)
