package com.example.messenger.presentation.components.common

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecureWindowTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun isSecure() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun `the window stays secure until the last secure screen goes away`() {
        var first by mutableStateOf(true)
        var second by mutableStateOf(true)
        compose.setContent {
            if (first) SecureWindow()
            if (second) SecureWindow()
        }
        compose.waitForIdle()
        assertEquals(true, isSecure())

        first = false
        compose.waitForIdle()
        assertEquals(true, isSecure())

        second = false
        compose.waitForIdle()
        assertEquals(false, isSecure())
    }

    @Test
    fun `a secure screen shown again secures the window again`() {
        var shown by mutableStateOf(true)
        compose.setContent { if (shown) SecureWindow() }
        compose.waitForIdle()

        shown = false
        compose.waitForIdle()
        shown = true
        compose.waitForIdle()

        assertEquals(true, isSecure())
    }
}
