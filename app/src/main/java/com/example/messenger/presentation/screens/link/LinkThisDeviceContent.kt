package com.example.messenger.presentation.screens.link

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.messenger.R
import com.example.messenger.presentation.components.common.PillButton
import com.example.messenger.presentation.components.common.SecureWindow
import com.example.messenger.presentation.components.common.model.PillButtonStyle
import com.example.messenger.presentation.theme.messengerTokens
import com.google.zxing.common.BitMatrix

@Composable
fun ColumnScope.LinkThisDeviceContent(
    onCancel: () -> Unit,
    viewModel: LinkThisDeviceViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tokens = messengerTokens
    val activity = LocalActivity.current
    SecureWindow()
    DisposableEffect(viewModel) {
        viewModel.start()
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.stop() }
    }
    Text(
        text = stringResource(R.string.link_qr_title),
        color = tokens.textPrimary,
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        text = stringResource(R.string.link_qr_body),
        color = tokens.textMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
    val qrText = state.qrText
    val error = state.error
    when {
        qrText != null -> {
            QrCodeImage(
                text = qrText,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = 280.dp)
                    .fillMaxWidth()
                    .testTag("link_qr"),
            )
            Text(
                text = stringResource(R.string.link_qr_waiting),
                color = tokens.textMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        error != null -> {
            Text(text = error.asString(), color = tokens.danger, style = MaterialTheme.typography.bodyMedium)
            PillButton(
                text = stringResource(R.string.link_show_new_code),
                onClick = {
                    viewModel.stop()
                    viewModel.start()
                },
            )
        }
        else -> CircularProgressIndicator(color = tokens.accent, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
    PillButton(
        text = stringResource(R.string.link_cancel),
        onClick = onCancel,
        style = PillButtonStyle.Neutral,
    )
}

@Composable
private fun QrCodeImage(text: String, modifier: Modifier = Modifier) {
    val bitmap = remember(text) { QrCodes.encode(text).toImageBitmap() }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(Color.White, RoundedCornerShape(16.dp))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.link_qr_description),
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
        )
    }
}

private fun BitMatrix.toImageBitmap(): ImageBitmap {
    val pixels = IntArray(width * height) { index ->
        if (get(index % width, index / width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
