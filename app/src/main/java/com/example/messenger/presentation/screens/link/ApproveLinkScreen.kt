package com.example.messenger.presentation.screens.link

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.messenger.R
import com.example.messenger.presentation.base.UiText
import com.example.messenger.presentation.components.common.PillButton
import com.example.messenger.presentation.components.common.SecureWindow
import com.example.messenger.presentation.components.common.model.PillButtonStyle
import com.example.messenger.presentation.screens.settings.SettingsSubScaffold
import com.example.messenger.presentation.theme.messengerTokens

@Composable
fun ApproveLinkScreen(
    onBack: () -> Unit,
    viewModel: ApproveLinkViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.lock() }
    if (state.step == ApproveLinkStep.Scan) SecureWindow()
    SettingsSubScaffold(title = stringResource(R.string.link_new_device), onBack = onBack) {
        when (val step = state.step) {
            ApproveLinkStep.Unlock -> UnlockStep(
                error = state.error,
                onUnlocked = viewModel::onUnlocked,
                onFailed = viewModel::onUnlockFailed,
            )
            ApproveLinkStep.Scan -> ScanStep(
                scanning = state.scanning,
                error = state.error,
                onScanned = viewModel::onScanned,
                onScanAgain = viewModel::scanAgain,
            )
            ApproveLinkStep.Checking -> Progress(stringResource(R.string.link_checking))
            is ApproveLinkStep.Confirm -> ConfirmStep(
                deviceName = step.deviceName,
                error = state.error,
                onConfirm = viewModel::confirm,
                onCancel = viewModel::cancelConfirm,
            )
            is ApproveLinkStep.Sending -> Progress(stringResource(R.string.link_sending, step.deviceName))
            is ApproveLinkStep.Linked -> {
                Heading(stringResource(R.string.link_done, step.deviceName))
                Muted(stringResource(R.string.link_done_body))
                PillButton(text = stringResource(R.string.link_done_action), onClick = onBack)
            }
        }
    }
}

@Composable
private fun UnlockStep(error: UiText?, onUnlocked: () -> Unit, onFailed: () -> Unit) {
    val activity = LocalActivity.current
    val title = stringResource(R.string.link_unlock_title)
    val subtitle = stringResource(R.string.link_unlock_subtitle)
    val prompt = {
        activity?.let { requestDeviceCredential(it, title, subtitle) { unlocked -> if (unlocked) onUnlocked() else onFailed() } }
    }
    LaunchedEffect(Unit) { prompt() }
    Muted(stringResource(R.string.link_new_device_intro))
    error?.let { ErrorText(it) }
    PillButton(text = stringResource(R.string.link_unlock_action), onClick = { prompt() })
}

@Composable
private fun ScanStep(scanning: Boolean, error: UiText?, onScanned: (String) -> Unit, onScanAgain: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (granted) {
        Muted(stringResource(R.string.link_scan_hint))
        QrScanner(
            scanning = scanning,
            onScanned = onScanned,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp)),
        )
    } else {
        Muted(stringResource(R.string.link_camera_needed))
        PillButton(text = stringResource(R.string.link_allow_camera), onClick = { launcher.launch(Manifest.permission.CAMERA) })
    }
    error?.let { ErrorText(it) }
    if (!scanning) PillButton(text = stringResource(R.string.link_scan_again), onClick = onScanAgain)
}

@Composable
private fun ConfirmStep(deviceName: String, error: UiText?, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Heading(stringResource(R.string.link_confirm_title, deviceName))
    Muted(stringResource(R.string.link_confirm_body, deviceName))
    error?.let { ErrorText(it) }
    PillButton(text = stringResource(R.string.link_confirm_action), onClick = onConfirm)
    PillButton(text = stringResource(R.string.link_cancel), onClick = onCancel, style = PillButtonStyle.Neutral)
}

@Composable
private fun ColumnScope.Progress(label: String) {
    CircularProgressIndicator(color = messengerTokens.accent, modifier = Modifier.align(Alignment.CenterHorizontally))
    Muted(label)
}

@Composable
private fun Heading(text: String) {
    Text(text = text, color = messengerTokens.textPrimary, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Muted(text: String) {
    Text(text = text, color = messengerTokens.textMuted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ErrorText(error: UiText) {
    Text(text = error.asString(), color = messengerTokens.danger, style = MaterialTheme.typography.bodyMedium)
}
