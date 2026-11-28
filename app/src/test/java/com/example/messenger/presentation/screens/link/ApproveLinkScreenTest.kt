package com.example.messenger.presentation.screens.link

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.device.LinkCandidate
import com.example.messenger.data.device.LinkInspection
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.theme.MessengerTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ApproveLinkScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val candidate = LinkCandidate(
        LinkRequest("uid1", "123e4567-e89b-42d3-a456-426614174000", ByteArray(32) { 1 }, ByteArray(32) { 2 }),
        "Google Pixel 9",
    )
    private val linker = mockk<DeviceLinker> { coEvery { inspect("uid1", "code") } returns LinkInspection.Ready(candidate) }
    private val viewModel = ApproveLinkViewModel(
        linker,
        mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" },
    )

    private fun isSecure() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun renderScanning() {
        viewModel.onUnlocked()
        compose.setContent { MessengerTheme { ApproveLinkScreen(onBack = {}, viewModel = viewModel) } }
        compose.waitForIdle()
    }

    @Test
    fun `the scan step blocks screenshots because the camera shows the link secret`() {
        renderScanning()

        assertEquals(ApproveLinkStep.Scan, viewModel.state.value.step)
        assertEquals(true, isSecure())
    }

    @Test
    fun `leaving the app locks the screen again`() {
        renderScanning()

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        assertEquals(ApproveLinkStep.Unlock, viewModel.state.value.step)
    }

    @Test
    fun `screenshots are allowed again once the code is scanned`() {
        renderScanning()

        viewModel.onScanned("code")
        compose.waitForIdle()

        assertEquals(ApproveLinkStep.Confirm("Google Pixel 9"), viewModel.state.value.step)
        assertEquals(false, isSecure())
    }
}
