package com.example.messenger.presentation.screens.link

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.theme.MessengerTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinkThisDeviceContentTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val request = LinkRequest("uid1", "123e4567-e89b-42d3-a456-426614174000", ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val linker = mockk<DeviceLinker> {
        coEvery { beginLink("uid1") } returns request
        coEvery { awaitLink(request) } coAnswers { awaitCancellation() }
    }
    private val viewModel = LinkThisDeviceViewModel(linker, mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" })
    private var shown by mutableStateOf(true)

    private fun render() {
        compose.setContent {
            MessengerTheme {
                Column {
                    if (shown) LinkThisDeviceContent(onCancel = { shown = false }, viewModel = viewModel)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun isSecure() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun `the link code screen blocks screenshots only while it is shown`() {
        render()
        assertTrue(isSecure())

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals(false, isSecure())
    }

    @Test
    fun `leaving the link code screen stops the wait and forgets the code`() {
        render()
        assertTrue(viewModel.state.value.qrText != null)

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertNull(viewModel.state.value.qrText)
    }

    @Test
    fun `the code fills its card so a camera can read it`() {
        render()

        val card = compose.onNodeWithTag("link_qr").getBoundsInRoot()
        val code = compose.onNodeWithContentDescription("Link code").getBoundsInRoot()

        assertTrue(code.right - code.left > (card.right - card.left) * 0.8f)
        assertTrue(code.bottom - code.top > (card.bottom - card.top) * 0.8f)
    }
}
