package com.shilapi.xcertplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.shilapi.xcertplay.HiCarLogLevel
import com.shilapi.xcertplay.host.R

/**
 * The diagnostic block: every probe the bring-up needs, on the page a driver can reach while
 * connected, plus the log tail the probes write into.
 *
 * Stateless, like the rest of the settings page: a probe is started by a callback and its result
 * arrives in the next [DiagnosticsUiState].
 */
@Composable
fun DiagnosticsSection(state: DiagnosticsUiState, actions: DiagnosticsActions) {
    // Three blocks, sixteen apart and eight inside — the rhythm every other pane uses. The page
    // used to be one column of 8 dp gaps, which made the level chips read as part of the buttons.
    Column(verticalArrangement = Arrangement.spacedBy(UiSpace.group)) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            // First, because it changes what the probes below will record: somebody about to
            // reproduce a failure should choose a level *before* the attempt, not after. Three
            // choices rather than a switch, because "off" is not "less detail" — it is a different
            // promise, and it has to be picked, not reached by turning something down.
            Text(stringResource(R.string.diag_log_title), style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
                // The same chip as every other choice on this page: Material's FilterChip has its
                // own height, corner and selected fill, and three of them next to the page's own
                // chips read as a control from a different product.
                for (level in HiCarLogLevel.entries) {
                    ChipButton(
                        text = logLevelLabel(level),
                        selected = state.logLevel == level,
                        onClick = { actions.onLogLevel(level) },
                    )
                }
            }
            Text(
                logLevelDetail(state.logLevel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
                // The key store is what the bind exchange signs with, and a broken one is invisible
                // until a phone is present. This runs the same calls without a phone.
                OutlinedButton(onClick = actions.onCryptoSelfTest, enabled = !state.probing) {
                    Text(stringResource(R.string.action_crypto_test))
                }
                OutlinedButton(onClick = actions.onDeviceAudit) {
                    Text(stringResource(R.string.action_device_audit))
                }
                // Explicitly triggered, read-only, and it says so: reading bt_config.conf needs su.
                OutlinedButton(onClick = actions.onRootProbe, enabled = !state.probing) {
                    Text(stringResource(R.string.action_root_probe))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
                // The microphone is a property of the head unit, so it can be tested with no phone at
                // all — which is the difference between finding out here and finding out on a drive.
                OutlinedButton(onClick = actions.onMicProbe, enabled = !state.micTesting) {
                    Text(
                        if (state.micTesting) {
                            stringResource(R.string.action_mic_testing)
                        } else {
                            stringResource(R.string.action_mic_test)
                        },
                    )
                }
                OutlinedButton(onClick = actions.onExport, enabled = !state.exporting) {
                    Text(
                        if (state.exporting) {
                            stringResource(R.string.action_exporting)
                        } else {
                            stringResource(R.string.action_export)
                        },
                    )
                }
                // Only offered once there is a file: a permanently grey button reads as broken.
                if (state.canShare) {
                    OutlinedButton(onClick = actions.onShare) { Text(stringResource(R.string.action_share)) }
                }
                // One press, sixty seconds, no advertisement of our own: the only way to read what
                // a real head unit actually puts on the air.
                OutlinedButton(onClick = actions.onSniff) { Text(stringResource(R.string.action_sniff)) }
            }
            if (state.exportNotice.isNotEmpty()) MonoLine(state.exportNotice)
            if (state.micNotice.isNotEmpty()) MonoLine(state.micNotice)
            // Live state of the session's own microphone, above the probe's verdict: the probe says
            // whether the hardware works, this says whether the phone is getting it right now.
            if (state.micStatus.isNotEmpty()) {
                Text(
                    state.micStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            Text(
                stringResource(R.string.log_hint, UiLogTail.SETTINGS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // In a card, because a log tail under a page of controls otherwise reads as loose text
            // that happens to be monospaced.
            HiCarCard(
                modifier = Modifier.fillMaxWidth(),
                padding = UiSpace.tight,
            ) {
                for (line in state.log.takeLast(UiLogTail.SETTINGS)) {
                    Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
            TextButton(onClick = actions.onClearLog) { Text(stringResource(R.string.action_clear_log)) }
        }
    }
}

/** The name of a level on the chip. */
@Composable
private fun logLevelLabel(level: HiCarLogLevel): String = stringResource(
    when (level) {
        HiCarLogLevel.OFF -> R.string.log_level_off
        HiCarLogLevel.NORMAL -> R.string.log_level_normal
        HiCarLogLevel.DETAILED -> R.string.log_level_detailed
    },
)

/** One sentence for the level that is chosen, the same shape as the option rows elsewhere. */
@Composable
private fun logLevelDetail(level: HiCarLogLevel): String = stringResource(
    when (level) {
        HiCarLogLevel.OFF -> R.string.log_level_off_detail
        HiCarLogLevel.NORMAL -> R.string.log_level_normal_detail
        HiCarLogLevel.DETAILED -> R.string.log_level_detailed_detail
    },
)
