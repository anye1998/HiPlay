package com.shilapi.xcertplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    Column(verticalArrangement = Arrangement.spacedBy(UiSpace.row)) {
        // First, because it changes what the probes below will record: somebody about to reproduce
        // a failure should choose a level *before* the attempt, not after. Three choices rather than
        // a switch, because "off" is not "less detail" — it is a different promise, and it has to be
        // picked, not reached by turning something down.
        Text(stringResource(R.string.diag_log_title), style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            for (level in HiCarLogLevel.entries) {
                FilterChip(
                    selected = state.logLevel == level,
                    onClick = { actions.onLogLevel(level) },
                    label = { Text(logLevelLabel(level)) },
                )
            }
        }
        Text(logLevelDetail(state.logLevel), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            // The key store is what the bind exchange signs with, and a broken one is invisible
            // until a phone is present. This runs the same calls without a phone.
            Button(onClick = actions.onCryptoSelfTest, enabled = !state.probing) {
                Text(stringResource(R.string.action_crypto_test))
            }
            Button(onClick = actions.onDeviceAudit) { Text(stringResource(R.string.action_device_audit)) }
            // Explicitly triggered, read-only, and it says so: reading bt_config.conf needs su.
            Button(onClick = actions.onRootProbe, enabled = !state.probing) {
                Text(stringResource(R.string.action_root_probe))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            // The export survives the session: a failed attempt is usually over by the time the
            // driver decides to report it, and a screenshot loses the part above the fold.
            Button(onClick = actions.onExport, enabled = !state.exporting) {
                Text(
                    if (state.exporting) {
                        stringResource(R.string.action_exporting)
                    } else {
                        stringResource(R.string.action_export)
                    },
                )
            }
            // Only offered once there is a file: a permanently grey button reads as broken.
            if (state.canShare) Button(onClick = actions.onShare) { Text(stringResource(R.string.action_share)) }
            // One press, sixty seconds, no advertisement of our own: the only way to read what a
            // real head unit actually puts on the air.
            Button(onClick = actions.onSniff) { Text(stringResource(R.string.action_sniff)) }
        }
        if (state.exportNotice.isNotEmpty()) MonoLine(state.exportNotice)
        TextButton(onClick = actions.onClearLog) { Text(stringResource(R.string.action_clear_log)) }
        Text(
            stringResource(R.string.log_hint, UiLogTail.SETTINGS),
            style = MaterialTheme.typography.bodySmall,
        )
        for (line in state.log.takeLast(UiLogTail.SETTINGS)) {
            Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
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
