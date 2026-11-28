package com.example.messenger.presentation.screens.recovery

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.example.messenger.R
import com.example.messenger.presentation.components.common.RoundedCard
import com.example.messenger.presentation.components.common.SettingsIconTile
import com.example.messenger.presentation.components.common.SettingsRow
import com.example.messenger.presentation.theme.messengerTokens

@Composable
fun RecoveryCodeBanner(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RoundedCard(modifier = modifier) {
        SettingsRow(
            title = stringResource(R.string.recovery_banner),
            onClick = onClick,
            leading = { SettingsIconTile(icon = Icons.Filled.Key, tint = messengerTokens.accent) },
        )
    }
}
