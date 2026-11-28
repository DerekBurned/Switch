package com.example.messenger.presentation.screens.devices

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.messenger.data.device.DeviceStatus
import com.example.messenger.data.device.LinkedDevice
import com.example.messenger.data.device.LinkedDevices
import com.example.messenger.data.device.RevokeResult
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.theme.MessengerTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinkedDevicesScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun device(
        id: String,
        name: String,
        status: DeviceStatus = DeviceStatus.Active,
        certified: Boolean = true,
        thisDevice: Boolean = false,
    ) = LinkedDevice(
        id = id,
        name = name,
        platform = "Android",
        appVersion = "1.0",
        createdAt = 1_700_000_000_000L,
        lastSeenAt = 1_700_000_500_000L,
        status = status,
        thisDevice = thisDevice,
        certified = certified && status == DeviceStatus.Active,
    )

    private val linkedDevices = mockk<LinkedDevices> {
        coEvery { list("uid1") } returns listOf(
            device("self", "This phone", thisDevice = true),
            device("tablet", "Tablet"),
            device("laptop", "Laptop"),
            device("pending", "New phone", status = DeviceStatus.Pending, certified = false),
            device("unverified", "Old phone", certified = false),
        )
        coEvery { revoke(any(), any(), any(), any()) } returns RevokeResult.Revoked
    }
    private val viewModel = LinkedDevicesViewModel(
        linkedDevices,
        mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" },
    )

    private var recoveryRequested = false

    private val prompts = mutableListOf<(Boolean) -> Unit>()

    private val capturingRequester: (Activity, String, String, (Boolean) -> Unit) -> Unit =
        { _, _, _, onResult -> prompts.add(onResult) }

    private fun render(
        requester: (Activity, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, onResult -> onResult(true) },
    ) {
        compose.setContent {
            MessengerTheme {
                LinkedDevicesScreen(
                    onBack = {},
                    onCreateRecoveryCode = { recoveryRequested = true },
                    viewModel = viewModel,
                    requestCredential = requester,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun answerPrompt(unlocked: Boolean) {
        compose.runOnIdle { prompts.single()(unlocked) }
        compose.waitForIdle()
    }

    private fun clickRemove(index: Int) {
        compose.onAllNodesWithText("Remove")[index].performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun count(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().size

    @Test
    fun `rows show their labels`() {
        render()

        compose.onNodeWithText("This device").assertExists()
        compose.onNodeWithText("Pending").assertExists()
        compose.onNodeWithText("Not verified").assertExists()
        compose.onAllNodesWithText("Remove").assertCountEquals(4)
    }

    @Test
    fun `an unnamed device gets a generic name`() {
        coEvery { linkedDevices.list("uid1") } returns listOf(
            device("self", "This phone", thisDevice = true),
            device("other", "${Char(0x202E)}\u0000"),
        )
        val unnamed = LinkedDevicesViewModel(
            linkedDevices,
            mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" },
        )
        compose.setContent {
            MessengerTheme { LinkedDevicesScreen(onBack = {}, onCreateRecoveryCode = {}, viewModel = unnamed) }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Unnamed device").assertExists()
    }

    @Test
    fun `the revoke dialog lists only the devices that keep access`() {
        render()
        val addedBefore = count("Added", substring = true)
        val lastActiveBefore = count("Last active", substring = true)

        clickRemove(0)

        compose.onNodeWithText("Remove Tablet?").assertExists()
        compose.onNodeWithText("Devices that keep access").assertExists()
        assertEquals(1 + 1, count("Laptop"))
        assertEquals(1, count("Tablet"))
        assertEquals(1, count("New phone"))
        assertEquals(1, count("Old phone"))
        assertEquals(1, count("This phone"))
        assertEquals(addedBefore + 1, count("Added", substring = true))
        assertEquals(lastActiveBefore + 1, count("Last active", substring = true))
        assertEquals(5 + 1, count("Android"))
        compose.onNodeWithText("Devices that aren't listed (pending or not verified) will need to be linked again.").assertExists()
    }

    @Test
    fun `the lost or stolen checkbox shows its warning`() {
        render()

        clickRemove(0)

        compose.onNodeWithText("Lost or stolen").assertExists()
        compose.onNodeWithText(
            "Also signs out every device, including this one. Use this if the device may be in someone else's hands.",
        ).assertExists()
    }

    @Test
    fun `confirming a removal revokes and offers a new recovery code`() {
        render()
        clickRemove(0)
        compose.onNodeWithText("Lost or stolen").performScrollTo().performClick()

        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        coVerify(exactly = 1) { linkedDevices.revoke("uid1", "tablet", setOf("laptop"), true) }
        compose.onNodeWithText("Device removed").assertExists()
        compose.onNodeWithText("Create recovery code").performClick()
        compose.waitForIdle()
        assertEquals(true, recoveryRequested)
    }

    @Test
    fun `a revoke asks for the device credential before doing anything`() {
        render(capturingRequester)
        clickRemove(0)

        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        assertEquals(1, prompts.size)
        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a revoke goes ahead once the credential passes`() {
        render(capturingRequester)
        clickRemove(0)
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        answerPrompt(true)

        coVerify(exactly = 1) { linkedDevices.revoke("uid1", "tablet", setOf("laptop"), false) }
    }

    @Test
    fun `a failed credential means no revoke and the unlock message`() {
        render(capturingRequester)
        clickRemove(0)
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        answerPrompt(false)

        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
        compose.onNodeWithText("Unlock this phone to remove a device.").assertExists()
        compose.onAllNodesWithText("Remove device").assertCountEquals(0)
    }

    @Test
    fun `a second tap while the prompt is up does not open another prompt`() {
        render(capturingRequester)
        clickRemove(0)
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Remove device").assertIsNotEnabled()
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        assertEquals(1, prompts.size)
    }

    @Test
    fun `a pending removal never asks for the credential`() {
        coEvery { linkedDevices.removePending("uid1", "pending") } returns true
        render(capturingRequester)

        clickRemove(2)
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        assertEquals(0, prompts.size)
        coVerify(exactly = 1) { linkedDevices.removePending("uid1", "pending") }
    }

    @Test
    fun `a failed sign out offers a retry that stays until it works`() {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.RevokedSignOutFailed
        coEvery { linkedDevices.signOutEverywhere() } returnsMany listOf(false, true)
        render()
        clickRemove(0)
        compose.onNodeWithText("Lost or stolen").performScrollTo().performClick()
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Sign out everywhere").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Device removed").assertExists()
        compose.onNodeWithText("Still couldn't sign out the other devices. Check your connection and try again.").assertExists()

        compose.onNodeWithText("Sign out everywhere").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Sign out everywhere").assertDoesNotExist()
        compose.onNodeWithText("Device removed").assertExists()
        coVerify(exactly = 2) { linkedDevices.signOutEverywhere() }
    }

    @Test
    fun `a pending device is removed after a simple confirmation`() {
        coEvery { linkedDevices.removePending("uid1", "pending") } returns true
        render()

        clickRemove(2)
        compose.onNodeWithText("Remove New phone?").assertExists()
        compose.onNodeWithText("Remove device").performClick()
        compose.waitForIdle()

        coVerify(exactly = 1) { linkedDevices.removePending("uid1", "pending") }
        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a failed load offers a retry`() {
        coEvery { linkedDevices.list("uid1") } returns null
        val failing = LinkedDevicesViewModel(
            linkedDevices,
            mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" },
        )
        compose.setContent {
            MessengerTheme { LinkedDevicesScreen(onBack = {}, onCreateRecoveryCode = {}, viewModel = failing) }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Try again").assertExists()
    }
}
