package com.example.messenger.presentation.screens.link

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricPrompt
import androidx.activity.ComponentActivity
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DeviceCredentialPromptTest {

    @Test
    fun `a phone without a screen lock goes straight through`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        val results = mutableListOf<Boolean>()

        requestDeviceCredential(activity, "title", "subtitle") { results += it }

        assertEquals(listOf(true), results)
    }

    @Test
    fun `only a successful unlock opens the gate`() {
        val results = mutableListOf<Boolean>()
        val callback = credentialCallback { results += it }

        callback.onAuthenticationSucceeded(mockk<BiometricPrompt.AuthenticationResult>(relaxed = true))
        callback.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "cancelled")
        callback.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, "locked out")
        callback.onAuthenticationFailed()

        assertEquals(listOf(true, false, false), results)
    }
}
