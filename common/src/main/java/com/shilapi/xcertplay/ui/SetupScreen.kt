package com.shilapi.xcertplay.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.shilapi.xcertplay.HiCarQrCode
import com.shilapi.xcertplay.hicar.HiCarPairingCode
import com.shilapi.xcertplay.host.R

/**
 * The page a driver sees before connecting.
 *
 * Two columns, because the window is 1066×523 rather than a phone: the code on the left is what the
 * driver reads and presses, the right column holds the two things that are looked at once — the QR
 * code and the three steps — with the log one link away instead of filling the lower half.
 *
 * Stateless on purpose: every value arrives in [state] and every press leaves through a callback.
 * The QR code is offered only while the radio is actually on air; a code for a car that is not
 * advertising sends the phone to a device that does not answer, and the failure looks like a bad
 * code rather than a switched-off radio.
 */
@Composable
fun SetupScreen(
    state: SetupUiState,
    pairing: PairingUiState,
    onSettings: () -> Unit,
    onToggle: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenLog: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(UiSpace.screen),
        horizontalArrangement = Arrangement.spacedBy(UiSpace.screen),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.app_title), style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onSettings) {
                    Icon(
                        HiCarIcons.settings,
                        contentDescription = stringResource(R.string.action_settings),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(UiSpace.group))
            SectionTitle(stringResource(R.string.setup_code_label))
            Text(
                state.pin,
                style = HiCarCodeStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = UiSpace.snug),
            )
            StatusPill(
                text = state.status,
                dot = when {
                    state.offersPairingCode -> hiCarColors.ok
                    state.running -> hiCarColors.warn
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                stringResource(R.string.setup_model_line, pairing.model, pairing.bluetoothAddress.ifBlank { "—" }),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = UiSpace.row),
            )
            Spacer(modifier = Modifier.height(UiSpace.section))
            if (state.missingPermissions.isNotEmpty()) {
                // Said next to the button that needs it, named as the platform names it: the grant
                // changes name with the Android version (Location below 13, Nearby devices from 13).
                Text(
                    stringResource(
                        R.string.setup_permission_missing,
                        state.missingPermissions.joinToString { it.substringAfterLast('.') },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = hiCarColors.warn,
                )
                TextButton(onClick = onOpenPermissions, modifier = Modifier.padding(bottom = UiSpace.row)) {
                    Text(stringResource(R.string.action_open_app_permissions))
                }
            }
            Spacer(modifier = Modifier.height(UiSpace.section))
            // Filled only when starting: once it is on air the only action is to undo it, and a
            // filled button there is the one a thumb finds by accident.
            if (state.running) {
                OutlinedButton(onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
                    Text(actionLabel(state))
                }
            } else {
                Button(onClick = onToggle, enabled = state.modelReady, modifier = Modifier.fillMaxWidth()) {
                    Text(actionLabel(state))
                }
            }
            Text(
                if (state.running) {
                    stringResource(R.string.setup_stop_note)
                } else {
                    stringResource(R.string.setup_start_note)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = UiSpace.row),
            )
            Text(
                stringResource(R.string.setup_pairing_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = UiSpace.row),
            )
        }

        Column(
            modifier = Modifier.weight(1f).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(UiSpace.group),
        ) {
            PairingCard(state, pairing)
            StepsCard(state)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // weight(1f, fill = false): without it the hint keeps its single-line intrinsic width
                // and pushes the link past the right edge, where it is clipped on a 1080-wide screen.
                Text(
                    stringResource(R.string.setup_log_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false).padding(end = UiSpace.row),
                )
                TextButton(onClick = onOpenLog) { Text(stringResource(R.string.setup_log_link)) }
            }
        }
    }
}

@Composable
private fun actionLabel(state: SetupUiState): String = when {
    !state.running -> stringResource(R.string.action_start)
    state.wirelessOn -> stringResource(R.string.action_stop_wireless)
    else -> stringResource(R.string.action_start_wireless)
}

/** The QR card: the code while on air, and an honest placeholder while not. */
@Composable
private fun PairingCard(state: SetupUiState, pairing: PairingUiState) {
    HiCarCard {
        val link = HiCarPairingCode.buildOrNull(
            model = pairing.model,
            bluetoothAddress = pairing.bluetoothAddress,
            pin = pairing.pin,
            deviceName = pairing.deviceName,
            supportsUsb = true,
        )
        val bitmap = remember(link) { link?.let { HiCarQrCode.bitmap(it, QrCodePixels) } }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(UiSpace.group),
        ) {
            if (state.offersPairingCode && bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.qr_content_description),
                    modifier = Modifier
                        .size(UiSize.qr)
                        .background(Color.White, RoundedCornerShape(UiSize.radiusSmall))
                        .padding(UiSpace.row),
                )
            } else {
                // Same size as a real code, so the page does not jump when Start is pressed.
                Box(
                    modifier = Modifier
                        .size(UiSize.qr)
                        .background(hiCarColors.surface2, RoundedCornerShape(UiSize.radiusSmall)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        HiCarIcons.qr,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(UiSpace.snug)) {
                Text(stringResource(R.string.setup_qr_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        state.offersPairingCode && bitmap != null -> stringResource(R.string.qr_help)
                        state.offersPairingCode ->
                            stringResource(
                                R.string.qr_unavailable,
                                HiCarPairingCode.problem(
                                    pairing.model,
                                    pairing.bluetoothAddress,
                                    pairing.pin,
                                    pairing.deviceName,
                                ) ?: "",
                            )
                        else -> stringResource(R.string.setup_qr_placeholder)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The three steps, in the order they are done, in the words a first-run driver needs. */
@Composable
private fun StepsCard(state: SetupUiState) {
    val steps = if (state.running) {
        listOf(
            stringResource(R.string.setup_step_pair),
            stringResource(R.string.setup_step_connect),
            stringResource(R.string.setup_step_session),
        )
    } else {
        listOf(
            stringResource(R.string.setup_step_start),
            stringResource(R.string.setup_step_pair),
            stringResource(R.string.setup_step_scan),
        )
    }
    HiCarCard {
        SectionTitle(stringResource(R.string.setup_steps_title))
        Column(
            modifier = Modifier.padding(top = UiSpace.row),
            verticalArrangement = Arrangement.spacedBy(UiSpace.row),
        ) {
            steps.forEachIndexed { index, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
                    Surface(
                        shape = RoundedCornerShape(UiSize.radiusSmall),
                        color = hiCarColors.surface2,
                        border = BorderStroke(UiSize.border, hiCarColors.border),
                    ) {
                        Text(
                            "${index + 1}",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        step,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Side length of the bitmap behind the QR code; the view scales it down to [UiSize.qr]. */
private const val QrCodePixels = 512
