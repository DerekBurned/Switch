package com.example.messenger.presentation.components.common

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.WeakHashMap

private val secureHolders = WeakHashMap<Window, Int>()

@Composable
internal fun SecureWindow() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        if (window != null) {
            val holders = secureHolders[window] ?: 0
            if (holders == 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            secureHolders[window] = holders + 1
        }
        onDispose {
            if (window != null) {
                val holders = (secureHolders[window] ?: 1) - 1
                if (holders <= 0) {
                    secureHolders.remove(window)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    secureHolders[window] = holders
                }
            }
        }
    }
}
