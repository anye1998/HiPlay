package com.shilapi.xcertplay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.shilapi.xcertplay.HiCarQrCode
import com.shilapi.xcertplay.hicar.HiCarPairingCode
import com.shilapi.xcertplay.host.R

/**
 * The page a driver sees before connecting: the code, the start button, and what happened.
 *
 * Stateless on purpose — every value arrives in [state] and every press leaves through a callback,
 * see [SetupUiState].
 */
@Composable
fun SetupScreen(
    state: SetupUiState,
    pairing: PairingUiState,
    onSettings: () -> Unit,
    onToggle: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(UiSpace.screen),
        verticalArrangement = Arrangement.spacedBy(UiSpace.section),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.app_title), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onSettings) { Text(stringResource(R.string.action_settings)) }
        }
        Text(stringResource(R.string.setup_status, state.status), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.setup_code_label), style = MaterialTheme.typography.bodyMedium)
        Text(
            state.pin,
            style = MaterialTheme.typography.displayMedium,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            stringResource(R.string.setup_code_help),
            style = MaterialTheme.typography.bodySmall,
        )
        // Only once the wireless half is actually on air: a QR code offered while the receiver is
        // idle (or while a cable-only run is waiting) sends the phone to a car that is not
        // advertising, and the failure looks like a bad code rather than a switched-off radio.
        if (state.offersPairingCode) PairingCode(pairing)
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.section)) {
            Button(onClick = onToggle, enabled = state.modelReady) {
                Text(
                    when {
                        !state.running -> stringResource(R.string.action_start)
                        state.wirelessOn -> stringResource(R.string.action_stop_wireless)
                        else -> stringResource(R.string.action_start_wireless)
                    },
                )
            }
        }
        if (state.missingPermissions.isNotEmpty()) {
            // The one grant this build cannot work without, said plainly next to the button that
            // needs it: without it the access point refuses and the phone is left after HiChain
            // with nowhere to dial. Named as the platform names it, because the name changes with
            // the Android version (Location below 13, Nearby devices from 13).
            Text(
                stringResource(
                    R.string.setup_permission_missing,
                    state.missingPermissions.joinToString { it.substringAfterLast('.') },
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onOpenPermissions) { Text(stringResource(R.string.action_open_app_permissions)) }
        }
        Text(
            if (state.running) {
                stringResource(R.string.setup_stop_note)
            } else {
                stringResource(R.string.setup_start_note)
            },
            style = MaterialTheme.typography.bodySmall,
        )
        // The reference receiver's README makes this a prerequisite on some devices, and it is
        // the opposite of the advice we had been giving (delete the phone's record / rotate the
        // identity), so it goes where a first-run driver cannot miss it.
        Text(
            stringResource(R.string.setup_pairing_help),
            style = MaterialTheme.typography.bodySmall,
        )
        Section(stringResource(R.string.section_recent_log))
        // A plain column, not a lazy list: this screen already scrolls as a whole, and a nested
        // lazy list inside a vertical scroll would be measured with an infinite height.
        for (line in state.log.takeLast(UiLogTail.SETUP)) {
            Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

/**
 * The QR code a phone scans instead of typing the code.
 *
 * It carries the head unit's own Bluetooth address, so the phone dials it directly instead of
 * finding it on the air — the one path that does not depend on the 0xFDEE advertisement being
 * recognised. The code is rebuilt whenever the address, the model or the PIN changes, because a
 * QR that disagrees with the screen is worse than none.
 */
@Composable
private fun PairingCode(state: PairingUiState) {
    val link = HiCarPairingCode.buildOrNull(
        model = state.model,
        bluetoothAddress = state.bluetoothAddress,
        pin = state.pin,
        deviceName = state.deviceName,
        supportsUsb = true,
    )
    val bitmap = remember(link) { link?.let { HiCarQrCode.bitmap(it, QrCodePixels) } }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.qr_content_description),
            modifier = Modifier
                .size(UiSize.qr)
                .background(Color.White)
                .padding(UiSpace.tight),
        )
        Text(
            stringResource(R.string.qr_help),
            style = MaterialTheme.typography.bodySmall,
        )
    } else {
        val why = HiCarPairingCode.problem(state.model, state.bluetoothAddress, state.pin, state.deviceName)
        if (why != null) {
            Text(stringResource(R.string.qr_unavailable, why), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Side length of the bitmap behind the QR code; the view scales it down to [UiSize.qr]. */
private const val QrCodePixels = 512
