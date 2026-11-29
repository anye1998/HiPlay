package com.shilapi.xcertplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.shilapi.xcertplay.host.R

/**
 * The connection block of the settings page.
 *
 * Everything a phone keys its trust against: the advertised model, the head unit's Bluetooth
 * address (the identity is derived from both), and the code. Each sentence next to a destructive
 * button says what it costs, because the driver presses these before every attempt.
 *
 * Stateless: the two text fields are the only place where a keystroke leaves the page, and both go
 * through a callback because the receiver is what validates and persists them — an id that is only
 * half typed must not become the advertised one.
 */
@Composable
fun ConnectionSection(state: ConnectionUiState, actions: ConnectionActions) {
    Column(verticalArrangement = Arrangement.spacedBy(UiSpace.row)) {
        OutlinedTextField(
            value = state.model,
            onValueChange = actions.onModel,
            label = { Text(stringResource(R.string.conn_model_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        // The model id is the one payload field that can be varied without a rebuild, and it is
        // the first thing a phone can reject: Huawei allocates these ids per product, so a random
        // one is not a head unit any phone has ever seen.
        TextButton(onClick = actions.onToggleModel) {
            Text(
                if (state.model == state.testModel) {
                    stringResource(R.string.conn_model_own, state.ownModel)
                } else {
                    stringResource(R.string.conn_model_test, state.testModel)
                },
            )
        }
        OutlinedTextField(
            value = state.bluetoothAddress,
            onValueChange = actions.onBluetoothAddress,
            label = { Text(stringResource(R.string.conn_bt_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            TextButton(onClick = actions.onReadBluetooth, enabled = !state.bluetoothReading) {
                Text(
                    if (state.bluetoothReading) {
                        stringResource(R.string.conn_bt_reading)
                    } else {
                        stringResource(R.string.conn_bt_read)
                    },
                )
            }
        }
        if (state.bluetoothMessage.isNotEmpty()) {
            Text(state.bluetoothMessage, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            stringResource(R.string.conn_bt_help),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            stringResource(R.string.conn_identity_help),
            style = MaterialTheme.typography.bodySmall,
        )
        MonoLine(stringResource(R.string.conn_identity_current, state.identity))
        TextButton(onClick = actions.onDeriveIdentity) { Text(stringResource(R.string.action_derive_identity)) }
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            Button(onClick = actions.onResetPairing) { Text(stringResource(R.string.action_reset_pairing)) }
            Button(onClick = actions.onDiscoverable) { Text(stringResource(R.string.action_discoverable)) }
            Button(onClick = actions.onRotateIdentity) { Text(stringResource(R.string.action_rotate_identity)) }
        }
        Text(
            stringResource(R.string.conn_reset_help),
            style = MaterialTheme.typography.bodySmall,
        )

        SettingSwitch(
            title = stringResource(R.string.switch_wired_title),
            detail = stringResource(R.string.switch_wired_detail),
            checked = state.wiredEnabled,
            onChange = actions.onWired,
        )
        SettingSwitch(
            title = stringResource(R.string.switch_cable_start_title),
            detail = stringResource(R.string.switch_cable_start_detail),
            checked = state.cableAutoStart,
            onChange = actions.onCableAutoStart,
        )
        SettingSwitch(
            title = stringResource(R.string.switch_redial_title),
            detail = stringResource(R.string.switch_redial_detail),
            checked = state.redialEnabled,
            onChange = actions.onRedial,
        )
        SettingSwitch(
            title = stringResource(R.string.switch_restore_wifi_title),
            detail = stringResource(R.string.switch_restore_wifi_detail),
            checked = state.restoreWifiEnabled,
            onChange = actions.onRestoreWifi,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            TextButton(onClick = actions.onAccessibilitySettings) {
                Text(stringResource(R.string.action_usb_auto_confirm))
            }
            TextButton(onClick = actions.onWifiSettings) {
                Text(stringResource(R.string.action_open_wifi))
            }
        }
        Text(
            stringResource(R.string.usb_accessibility_help),
            style = MaterialTheme.typography.bodySmall,
        )

        Text(stringResource(R.string.section_vehicle_bus), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
            Button(onClick = actions.onRequestAdb, enabled = !state.adbBusy) {
                Text(
                    if (state.adbBusy) {
                        stringResource(R.string.adb_waiting)
                    } else {
                        stringResource(R.string.action_adb_request)
                    },
                )
            }
            TextButton(onClick = actions.onRefreshAdb, enabled = !state.adbBusy) {
                Text(stringResource(R.string.action_recheck))
            }
        }
        MonoLine(stringResource(R.string.conn_adb_state, state.adbState))
        if (state.adbMessage.isNotEmpty()) {
            Text(state.adbMessage, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            stringResource(R.string.adb_help),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A titled switch with its explanation; both the connection and the diagnostic block use it. */
@Composable
internal fun SettingSwitch(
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
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
