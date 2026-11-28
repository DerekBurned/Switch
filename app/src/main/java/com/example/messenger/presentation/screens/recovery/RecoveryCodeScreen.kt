package com.example.messenger.presentation.screens.recovery

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.messenger.R
import com.example.messenger.data.crypto.RecoveryStatus
import com.example.messenger.presentation.components.common.PillButton
import com.example.messenger.presentation.components.common.RoundedCard
import com.example.messenger.presentation.components.common.model.PillButtonStyle
import com.example.messenger.presentation.screens.settings.SettingsSubScaffold
import com.example.messenger.presentation.theme.messengerTokens
import kotlinx.coroutines.delay

@Composable
fun RecoveryCodeScreen(
    onBack: () -> Unit,
    viewModel: RecoveryCodeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tokens = messengerTokens
    SettingsSubScaffold(title = stringResource(R.string.recovery_settings_row), onBack = onBack) {
        Muted(stringResource(R.string.recovery_screen_intro))
        val pending = state.pendingCode
        val visible = state.visibleCode
        when {
            pending != null -> {
                CodeCard(code = pending)
                Muted(stringResource(R.string.recovery_save_warning))
                state.error?.let { error ->
                    Text(text = error.asString(), color = tokens.danger, style = MaterialTheme.typography.bodyMedium)
                }
                PillButton(
                    text = stringResource(R.string.recovery_confirm_saved),
                    onClick = viewModel::confirmSaved,
                    loading = state.saving,
                )
                PillButton(
                    text = stringResource(R.string.recovery_cancel),
                    onClick = viewModel::cancelPending,
                    style = PillButtonStyle.Neutral,
                    enabled = !state.saving,
                )
            }
            state.status == RecoveryStatus.Saved(viewableHere = true) -> {
                if (visible != null) {
                    CodeCard(code = visible)
                    PillButton(
                        text = stringResource(R.string.recovery_hide),
                        onClick = viewModel::hide,
                        style = PillButtonStyle.Neutral,
                    )
                } else {
                    PillButton(text = stringResource(R.string.recovery_show), onClick = viewModel::show)
                }
                PillButton(
                    text = stringResource(R.string.recovery_create_new),
                    onClick = viewModel::create,
                    style = PillButtonStyle.Neutral,
                )
            }
            state.status == RecoveryStatus.Saved(viewableHere = false) -> {
                Muted(stringResource(R.string.recovery_screen_elsewhere))
                PillButton(text = stringResource(R.string.recovery_create_new), onClick = viewModel::create)
            }
            else -> {
                Muted(stringResource(R.string.recovery_screen_none))
                PillButton(text = stringResource(R.string.recovery_create), onClick = viewModel::create)
            }
        }
    }
    if (state.confirmReplace) {
        AlertDialog(
            onDismissRequest = viewModel::dismissReplace,
            title = { Text(stringResource(R.string.recovery_replace_title)) },
            text = { Text(stringResource(R.string.recovery_replace_body)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmReplace) {
                    Text(stringResource(R.string.recovery_replace_confirm), color = tokens.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissReplace) {
                    Text(stringResource(R.string.recovery_cancel))
                }
            },
        )
    }
}

@Composable
private fun CodeCard(code: String) {
    val context = LocalContext.current
    val tokens = messengerTokens
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    RoundedCard {
        Text(
            text = code.replace('-', ' '),
            color = tokens.textPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = 30.sp,
            modifier = Modifier
                .testTag("recovery_code_value")
                .padding(horizontal = 20.dp, vertical = 18.dp),
        )
    }
    PillButton(
        text = stringResource(if (copied) R.string.recovery_copied else R.string.recovery_copy),
        onClick = {
            copySensitive(context, context.getString(R.string.recovery_settings_row), code)
            copied = true
        },
        style = PillButtonStyle.Neutral,
    )
}

@Composable
private fun Muted(text: String) {
    Text(
        text = text,
        color = messengerTokens.textMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
}

private fun copySensitive(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    val sensitiveKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        "android.content.extra.IS_SENSITIVE"
    }
    clip.description.extras = PersistableBundle().apply { putBoolean(sensitiveKey, true) }
    clipboard.setPrimaryClip(clip)
}
