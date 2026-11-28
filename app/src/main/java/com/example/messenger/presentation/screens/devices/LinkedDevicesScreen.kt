package com.example.messenger.presentation.screens.devices

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.messenger.R
import com.example.messenger.data.device.DeviceStatus
import com.example.messenger.data.device.LinkedDevice
import com.example.messenger.presentation.base.ObserveAsEvents
import com.example.messenger.presentation.components.common.CardDivider
import com.example.messenger.presentation.components.common.PillButton
import com.example.messenger.presentation.components.common.RoundedCard
import com.example.messenger.presentation.screens.link.requestDeviceCredential
import com.example.messenger.presentation.screens.settings.SettingsSubScaffold
import com.example.messenger.presentation.theme.MessengerTheme
import com.example.messenger.presentation.theme.messengerTokens
import com.example.messenger.util.DateUtils

@Composable
fun LinkedDevicesScreen(
    onBack: () -> Unit,
    onCreateRecoveryCode: () -> Unit,
    viewModel: LinkedDevicesViewModel = hiltViewModel(),
    requestCredential: (Activity, String, String, (Boolean) -> Unit) -> Unit = ::requestDeviceCredential,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var promptOpen by remember { mutableStateOf(false) }
    val unlockTitle = stringResource(R.string.devices_unlock_title)
    val unlockSubtitle = stringResource(R.string.devices_unlock_subtitle)
    ObserveAsEvents(viewModel.effect) { effect ->
        when (effect) {
            LinkedDevicesEffect.OpenRecoveryCode -> onCreateRecoveryCode()
        }
    }
    LinkedDevicesContent(
        state = state,
        onIntent = viewModel::dispatch,
        onBack = onBack,
        onConfirmRemoval = {
            val removal = state.removal
            if (removal == null || state.working || state.unlocking || promptOpen) {
                Unit
            } else if (removal !is Removal.Revoke) {
                viewModel.dispatch(LinkedDevicesIntent.ConfirmRemoval(removal))
            } else if (activity == null) {
                viewModel.dispatch(LinkedDevicesIntent.CredentialFailed)
            } else {
                promptOpen = true
                viewModel.dispatch(LinkedDevicesIntent.UnlockStarted)
                requestCredential(activity, unlockTitle, unlockSubtitle) { unlocked ->
                    promptOpen = false
                    viewModel.dispatch(
                        if (unlocked) LinkedDevicesIntent.ConfirmRemoval(removal) else LinkedDevicesIntent.CredentialFailed,
                    )
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LinkedDevicesContent(
    state: LinkedDevicesState,
    onIntent: (LinkedDevicesIntent) -> Unit,
    onBack: () -> Unit,
    onConfirmRemoval: () -> Unit,
) {
    val refreshState = rememberPullToRefreshState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pullToRefresh(
                isRefreshing = state.refreshing,
                state = refreshState,
                onRefresh = { onIntent(LinkedDevicesIntent.Refresh) },
            ),
    ) {
        SettingsSubScaffold(title = stringResource(R.string.devices_title), onBack = onBack) {
            state.message?.let {
                Banner(
                    text = it.asString(),
                    offersRecovery = state.messageOffersRecovery,
                    onCreateCode = { onIntent(LinkedDevicesIntent.CreateRecoveryCode) },
                    onDismiss = { onIntent(LinkedDevicesIntent.DismissMessage) },
                )
            }
            when {
                state.loading -> {
                    CircularProgressIndicator(
                        color = messengerTokens.accent,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    Muted(stringResource(R.string.devices_loading))
                }
                state.loadFailed -> {
                    Muted(stringResource(R.string.devices_load_failed))
                    PillButton(
                        text = stringResource(R.string.devices_retry),
                        onClick = { onIntent(LinkedDevicesIntent.Retry) },
                    )
                }
                else -> RoundedCard {
                    state.devices.forEachIndexed { index, device ->
                        if (index > 0) CardDivider()
                        DeviceRow(
                            device = device,
                            enabled = !state.working,
                            onRemove = { onIntent(LinkedDevicesIntent.RemoveClicked(device)) },
                        )
                    }
                }
            }
        }
        PullToRefreshDefaults.Indicator(
            state = refreshState,
            isRefreshing = state.refreshing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 72.dp),
        )
    }
    when (val removal = state.removal) {
        is Removal.Pending -> PendingDialog(
            removal = removal,
            working = state.working || state.unlocking,
            onConfirm = onConfirmRemoval,
            onDismiss = { onIntent(LinkedDevicesIntent.DismissRemoval) },
        )
        is Removal.Revoke -> RevokeDialog(
            removal = removal,
            working = state.working || state.unlocking,
            onStolenChange = { onIntent(LinkedDevicesIntent.StolenChanged(it)) },
            onConfirm = onConfirmRemoval,
            onDismiss = { onIntent(LinkedDevicesIntent.DismissRemoval) },
        )
        null -> Unit
    }
    state.outcome?.let { outcome ->
        OutcomeDialog(
            outcome = outcome,
            working = state.working,
            onRetrySignOut = { onIntent(LinkedDevicesIntent.RetrySignOut) },
            onCreateCode = { onIntent(LinkedDevicesIntent.CreateRecoveryCode) },
            onLater = { onIntent(LinkedDevicesIntent.DismissOutcome) },
        )
    }
}

@Composable
private fun DeviceRow(device: LinkedDevice, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DeviceDetails(device = device)
            val tags = deviceTags(device)
            if (tags.isNotEmpty()) {
                Text(
                    text = tags.joinToString(" - "),
                    color = if (device.thisDevice) messengerTokens.accent else messengerTokens.danger,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (!device.thisDevice) {
            TextButton(onClick = onRemove, enabled = enabled) {
                Text(text = stringResource(R.string.devices_remove), color = messengerTokens.danger)
            }
        }
    }
}

@Composable
private fun deviceTags(device: LinkedDevice): List<String> = buildList {
    if (device.thisDevice) add(stringResource(R.string.devices_this_device))
    if (device.status == DeviceStatus.Pending) {
        add(stringResource(R.string.devices_pending))
    } else if (!device.certified && !device.thisDevice) {
        add(stringResource(R.string.devices_not_verified))
    }
}

@Composable
private fun DeviceDetails(device: LinkedDevice) {
    val tokens = messengerTokens
    Text(
        text = cleanDeviceText(device.name) ?: stringResource(R.string.devices_unnamed),
        color = tokens.textPrimary,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
    )
    Text(
        text = cleanDeviceText(device.platform) ?: stringResource(R.string.devices_unknown_platform),
        color = tokens.textMuted,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
    )
    Text(
        text = stringResource(R.string.devices_added, dayText(device.createdAt)),
        color = tokens.textMuted,
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        text = stringResource(R.string.devices_last_active, dayAndTimeText(device.lastSeenAt)),
        color = tokens.textMuted,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun dayText(timestamp: Long?): String =
    if (timestamp == null || timestamp <= 0L) {
        stringResource(R.string.devices_date_unknown)
    } else {
        DateUtils.formatDayDivider(timestamp)
    }

@Composable
private fun dayAndTimeText(timestamp: Long?): String =
    if (timestamp == null || timestamp <= 0L) {
        stringResource(R.string.devices_date_unknown)
    } else {
        "${DateUtils.formatDayDivider(timestamp)}, ${DateUtils.formatMessageTime(timestamp)}"
    }

@Composable
private fun PendingDialog(removal: Removal.Pending, working: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val name = cleanDeviceText(removal.device.name) ?: stringResource(R.string.devices_unnamed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.devices_remove_title, name)) },
        text = { Text(stringResource(R.string.devices_remove_pending_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !working) {
                Text(text = stringResource(R.string.devices_remove_confirm), color = messengerTokens.danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !working) { Text(stringResource(R.string.devices_cancel)) }
        },
    )
}

@Composable
private fun RevokeDialog(
    removal: Removal.Revoke,
    working: Boolean,
    onStolenChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = messengerTokens
    val name = cleanDeviceText(removal.device.name) ?: stringResource(R.string.devices_unnamed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.devices_remove_title, name), maxLines = 2) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.devices_remove_body), style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.devices_receivers_heading),
                    color = tokens.textPrimary,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (removal.receivers.isEmpty()) {
                    Muted(stringResource(R.string.devices_receivers_none))
                }
                removal.receivers.forEach { receiver ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { DeviceDetails(device = receiver) }
                }
                Muted(stringResource(R.string.devices_receivers_note))
                Muted(stringResource(R.string.devices_recovery_note))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = removal.stolen,
                            enabled = !working,
                            role = Role.Checkbox,
                            onValueChange = onStolenChange,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = removal.stolen,
                        onCheckedChange = null,
                        enabled = !working,
                        colors = CheckboxDefaults.colors(checkedColor = tokens.danger),
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = stringResource(R.string.devices_stolen_label),
                        color = tokens.textPrimary,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Text(
                    text = stringResource(R.string.devices_stolen_warning),
                    color = tokens.danger,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !working) {
                Text(text = stringResource(R.string.devices_remove_confirm), color = tokens.danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !working) { Text(stringResource(R.string.devices_cancel)) }
        },
    )
}

@Composable
private fun OutcomeDialog(
    outcome: RevokeOutcome,
    working: Boolean,
    onRetrySignOut: () -> Unit,
    onCreateCode: () -> Unit,
    onLater: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.devices_outcome_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.devices_outcome_body))
                if (outcome.stolen && !outcome.signOutFailed) Text(stringResource(R.string.devices_outcome_stolen))
                if (outcome.signOutFailed) {
                    Text(stringResource(R.string.devices_outcome_signout_failed))
                    if (outcome.retryFailed) {
                        Text(
                            text = stringResource(R.string.devices_outcome_signout_retry_failed),
                            color = messengerTokens.danger,
                        )
                    }
                    if (working) {
                        CircularProgressIndicator(color = messengerTokens.accent)
                    } else {
                        TextButton(onClick = onRetrySignOut) {
                            Text(text = stringResource(R.string.devices_outcome_signout_retry), color = messengerTokens.danger)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCreateCode) { Text(stringResource(R.string.devices_outcome_create_code)) }
        },
        dismissButton = {
            TextButton(onClick = onLater) { Text(stringResource(R.string.devices_outcome_later)) }
        },
    )
}

@Composable
private fun Banner(text: String, offersRecovery: Boolean, onCreateCode: () -> Unit, onDismiss: () -> Unit) {
    RoundedCard {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = text, color = messengerTokens.danger, style = MaterialTheme.typography.bodyMedium)
            if (offersRecovery) {
                TextButton(onClick = onCreateCode) { Text(stringResource(R.string.devices_message_create_code)) }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.devices_dismiss)) }
        }
    }
}

@Composable
private fun ColumnScope.Muted(text: String) {
    Text(text = text, color = messengerTokens.textMuted, style = MaterialTheme.typography.bodyMedium)
}

@Preview(showBackground = true)
@Composable
private fun LinkedDevicesPreview() {
    val now = System.currentTimeMillis()
    MessengerTheme {
        LinkedDevicesContent(
            state = LinkedDevicesState(
                loading = false,
                devices = listOf(
                    LinkedDevice("a", "Pixel 9", "Android", "1.0", now - 86_400_000L * 30, now, DeviceStatus.Active, true, true),
                    LinkedDevice("b", "Tablet", "Android", "1.0", now - 86_400_000L * 5, now - 3_600_000L, DeviceStatus.Active, false, true),
                    LinkedDevice("c", null, null, null, null, null, DeviceStatus.Pending, false, false),
                ),
            ),
            onIntent = {},
            onBack = {},
            onConfirmRemoval = {},
        )
    }
}
