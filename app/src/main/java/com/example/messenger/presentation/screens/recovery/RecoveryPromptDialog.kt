package com.example.messenger.presentation.screens.recovery

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.messenger.R

@Composable
fun RecoveryPromptDialog(
    onCreate: () -> Unit,
    onLater: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.recovery_prompt_title)) },
        text = { Text(stringResource(R.string.recovery_prompt_body)) },
        confirmButton = {
            TextButton(onClick = onCreate) { Text(stringResource(R.string.recovery_prompt_create)) }
        },
        dismissButton = {
            TextButton(onClick = onLater) { Text(stringResource(R.string.recovery_prompt_later)) }
        },
    )
}
