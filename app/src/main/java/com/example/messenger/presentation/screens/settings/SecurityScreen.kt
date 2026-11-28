package com.example.messenger.presentation.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.messenger.R
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.presentation.components.common.CardDivider
import com.example.messenger.presentation.components.common.RoundedCard
import com.example.messenger.presentation.components.common.SettingsRow
import com.example.messenger.presentation.featureflag.featureEnabled

@Composable
fun SecurityScreen(
    onBack: () -> Unit,
    recoverySaved: Boolean = false,
    onRecoveryCodeClick: () -> Unit = {},
    onLinkDeviceClick: () -> Unit = {},
    onLinkedDevicesClick: () -> Unit = {},
) {
    SettingsSubScaffold(title = "Security", onBack = onBack) {
        RoundedCard {
            SettingsRow(
                title = stringResource(R.string.recovery_settings_row),
                trailingText = stringResource(
                    if (recoverySaved) R.string.recovery_settings_saved else R.string.recovery_settings_not_set,
                ),
                onClick = onRecoveryCodeClick,
            )
            if (featureEnabled(FeatureFlag.LINKED_DEVICES)) {
                CardDivider()
                SettingsRow(title = stringResource(R.string.link_new_device), onClick = onLinkDeviceClick)
                CardDivider()
                SettingsRow(title = stringResource(R.string.devices_row), onClick = onLinkedDevicesClick)
            }
        }
        if (featureEnabled(FeatureFlag.SETTINGS_SECURITY_PLACEHOLDERS)) {
            RoundedCard {
                SettingsRow(title = "Two-step verification", onClick = {})
                CardDivider()
                SettingsRow(title = "Passcode lock", onClick = {})
                if (!featureEnabled(FeatureFlag.LINKED_DEVICES)) {
                    CardDivider()
                    SettingsRow(title = "Active sessions", onClick = {})
                }
            }
        }
    }
}
