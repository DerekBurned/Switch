package com.example.messenger.presentation.screens.recovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.messenger.R
import com.example.messenger.data.crypto.E2eeState
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.presentation.components.common.MessengerInputField
import com.example.messenger.presentation.components.common.PillButton
import com.example.messenger.presentation.components.common.model.PillButtonStyle
import com.example.messenger.presentation.featureflag.featureEnabled
import com.example.messenger.presentation.screens.link.LinkThisDeviceContent
import com.example.messenger.presentation.theme.Dimens
import com.example.messenger.presentation.theme.messengerTokens

@Composable
fun KeyRestoreScreen(
    state: E2eeState,
    viewModel: KeyRestoreViewModel,
    onLogout: () -> Unit,
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val linkingAllowed = featureEnabled(FeatureFlag.LINKED_DEVICES)
    var linking by rememberSaveable { mutableStateOf(false) }
    val needsKeys = state is E2eeState.NeedsLink || state is E2eeState.Behind
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimens.screenPadding, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val onLinkDevice = if (linkingAllowed) ({ linking = true }) else null
        when {
            linking && linkingAllowed && needsKeys -> LinkThisDeviceContent(onCancel = { linking = false })
            state is E2eeState.NeedsLink -> RestoreForm(
                ui = ui,
                title = stringResource(
                    when {
                        state.removed -> R.string.recovery_removed_title
                        state.hasVault -> R.string.recovery_restore_title
                        else -> R.string.recovery_link_title
                    },
                ),
                body = stringResource(
                    when {
                        state.removed -> R.string.recovery_removed_body
                        state.hasVault -> R.string.recovery_restore_body
                        else -> R.string.recovery_link_body
                    },
                ),
                showCheckAgain = !state.hasVault,
                onCodeChange = viewModel::onCodeChange,
                onRestore = viewModel::restore,
                onCheckAgain = viewModel::refresh,
                onStartFresh = viewModel::requestStartFresh,
                onLinkDevice = onLinkDevice,
            )
            state is E2eeState.Behind -> RestoreForm(
                ui = ui,
                title = stringResource(R.string.recovery_behind_title),
                body = stringResource(if (state.hasVault) R.string.recovery_behind_body else R.string.recovery_behind_link_body),
                showCheckAgain = !state.hasVault,
                onCodeChange = viewModel::onCodeChange,
                onRestore = viewModel::restore,
                onCheckAgain = viewModel::refresh,
                onStartFresh = viewModel::requestStartFresh,
                onLinkDevice = onLinkDevice,
            )
            state == E2eeState.Offline -> OfflineContent(onRetry = viewModel::refresh)
            else -> ResolvingContent()
        }
        Spacer(modifier = Modifier.weight(1f))
        TextButton(
            onClick = onLogout,
            enabled = !ui.busy,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text(stringResource(R.string.recovery_log_out), color = messengerTokens.textMuted)
        }
    }
    if (ui.confirmStartFresh) {
        AlertDialog(
            onDismissRequest = viewModel::dismissStartFresh,
            title = { Text(stringResource(R.string.recovery_start_fresh_title)) },
            text = { Text(stringResource(R.string.recovery_start_fresh_body)) },
            confirmButton = {
                TextButton(onClick = viewModel::startFresh) {
                    Text(stringResource(R.string.recovery_start_fresh), color = messengerTokens.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissStartFresh) {
                    Text(stringResource(R.string.recovery_cancel))
                }
            },
        )
    }
}

@Composable
private fun ColumnScope.RestoreForm(
    ui: KeyRestoreUiState,
    title: String,
    body: String,
    showCheckAgain: Boolean,
    onCodeChange: (String) -> Unit,
    onRestore: () -> Unit,
    onCheckAgain: () -> Unit,
    onStartFresh: () -> Unit,
    onLinkDevice: (() -> Unit)?,
) {
    val tokens = messengerTokens
    Title(title)
    Body(body)
    if (onLinkDevice != null) {
        PillButton(
            text = stringResource(R.string.link_this_device),
            onClick = onLinkDevice,
            enabled = !ui.busy,
            modifier = Modifier.testTag("link_this_device"),
        )
    }
    MessengerInputField(
        value = ui.code,
        onValueChange = onCodeChange,
        placeholder = stringResource(R.string.recovery_code_placeholder),
        modifier = Modifier.testTag("recovery_code_input"),
        enabled = !ui.busy,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onRestore() }),
    )
    ui.error?.let { error ->
        Text(
            text = error.asString(),
            color = tokens.danger,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    PillButton(
        text = stringResource(R.string.recovery_restore_action),
        onClick = onRestore,
        enabled = ui.code.isNotBlank(),
        loading = ui.busy,
    )
    if (showCheckAgain) {
        PillButton(
            text = stringResource(R.string.recovery_check_again),
            onClick = onCheckAgain,
            style = PillButtonStyle.Neutral,
            enabled = !ui.busy,
        )
    }
    PillButton(
        text = stringResource(R.string.recovery_start_fresh),
        onClick = onStartFresh,
        style = PillButtonStyle.Neutral,
        enabled = !ui.busy,
    )
}

@Composable
private fun OfflineContent(onRetry: () -> Unit) {
    Title(stringResource(R.string.recovery_offline_title))
    Body(stringResource(R.string.recovery_offline_body))
    PillButton(text = stringResource(R.string.recovery_retry), onClick = onRetry)
}

@Composable
private fun ResolvingContent() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 120.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = messengerTokens.accent)
            Spacer(modifier = Modifier.height(16.dp))
            Body(stringResource(R.string.recovery_resolving), align = TextAlign.Center)
        }
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text = text,
        color = messengerTokens.textPrimary,
        style = MaterialTheme.typography.headlineSmall,
    )
}

@Composable
private fun Body(text: String, align: TextAlign = TextAlign.Start) {
    Text(
        text = text,
        color = messengerTokens.textMuted,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = align,
    )
}
