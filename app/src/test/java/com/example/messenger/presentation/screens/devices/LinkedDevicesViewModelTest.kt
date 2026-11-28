package com.example.messenger.presentation.screens.devices

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.R
import com.example.messenger.data.device.DeviceStatus
import com.example.messenger.data.device.LinkedDevice
import com.example.messenger.data.device.LinkedDevices
import com.example.messenger.data.device.RevokeResult
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import com.example.messenger.testutil.MainDispatcherExtension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

@OptIn(ExperimentalCoroutinesApi::class)
class LinkedDevicesViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val self = device("self", "This phone", thisDevice = true)
    private val tablet = device("tablet", "Tablet")
    private val laptop = device("laptop", "Laptop")
    private val pending = device("pending", "New phone", status = DeviceStatus.Pending, certified = false)
    private val unverified = device("unverified", "Old phone", certified = false)
    private val revoked = device("revoked", "Gone", status = DeviceStatus.Revoked, certified = false)

    private val linkedDevices = mockk<LinkedDevices> {
        coEvery { list("uid1") } returns listOf(self, tablet, laptop, pending, unverified, revoked)
        coEvery { revoke(any(), any(), any(), any()) } returns RevokeResult.Revoked
        coEvery { removePending(any(), any()) } returns true
    }
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" }

    private fun viewModel() = LinkedDevicesViewModel(linkedDevices, auth)

    private fun LinkedDevicesState.messageId() = (message as? UiText.StringResource)?.id

    private fun LinkedDevicesViewModel.confirm() {
        dispatch(LinkedDevicesIntent.ConfirmRemoval(checkNotNull(state.value.removal)))
    }

    private fun LinkedDevicesViewModel.startRevoking(target: LinkedDevice = tablet) {
        dispatch(LinkedDevicesIntent.RemoveClicked(target))
    }

    @Test
    fun `opening the screen loads the devices and hides revoked rows`() = runTest {
        val viewModel = viewModel()

        val state = viewModel.state.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadFailed).isFalse()
        assertThat(state.devices.map { it.id }).containsExactly("self", "tablet", "laptop", "pending", "unverified")
    }

    @Test
    fun `a failed load shows the error and retry loads again`() = runTest {
        coEvery { linkedDevices.list("uid1") } returns null
        val viewModel = viewModel()

        assertThat(viewModel.state.value.loadFailed).isTrue()
        assertThat(viewModel.state.value.loading).isFalse()

        coEvery { linkedDevices.list("uid1") } returns listOf(self, tablet)
        viewModel.dispatch(LinkedDevicesIntent.Retry)

        assertThat(viewModel.state.value.loadFailed).isFalse()
        assertThat(viewModel.state.value.devices.map { it.id }).containsExactly("self", "tablet")
    }

    @Test
    fun `refresh reloads the list`() = runTest {
        val viewModel = viewModel()
        coEvery { linkedDevices.list("uid1") } returns listOf(self)

        viewModel.dispatch(LinkedDevicesIntent.Refresh)

        assertThat(viewModel.state.value.devices.map { it.id }).containsExactly("self")
        assertThat(viewModel.state.value.refreshing).isFalse()
    }

    @Test
    fun `the receiving list excludes the target this device pending and unverified rows`() = runTest {
        val viewModel = viewModel()

        viewModel.startRevoking(tablet)

        val removal = viewModel.state.value.removal
        assertThat(removal).isNotNull().isInstanceOf(Removal.Revoke::class)
        assertThat((removal as Removal.Revoke).receivers.map { it.id }).containsExactly("laptop")
        assertThat(removal.stolen).isFalse()
    }

    @Test
    fun `an unverified device can be removed with the verified ones receiving`() = runTest {
        val viewModel = viewModel()

        viewModel.startRevoking(unverified)

        val removal = viewModel.state.value.removal as Removal.Revoke
        assertThat(removal.receivers.map { it.id }).containsExactly("tablet", "laptop")
    }

    @Test
    fun `this device cannot be removed`() = runTest {
        val viewModel = viewModel()

        viewModel.startRevoking(self)

        assertThat(viewModel.state.value.removal).isNull()
    }

    @Test
    fun `a pending device opens the simple confirmation`() = runTest {
        val viewModel = viewModel()

        viewModel.startRevoking(pending)

        assertThat(viewModel.state.value.removal).isEqualTo(Removal.Pending(pending))
    }

    @Test
    fun `revoking passes exactly the shown receivers and the stolen flag`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))

        viewModel.confirm()

        coVerify(exactly = 1) { linkedDevices.revoke("uid1", "tablet", setOf("laptop"), true) }
    }

    @Test
    fun `revoking without the stolen box passes false`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.confirm()

        coVerify(exactly = 1) { linkedDevices.revoke("uid1", "tablet", setOf("laptop"), false) }
    }

    @Test
    fun `confirming without a open dialog does nothing`() = runTest {
        val viewModel = viewModel()

        viewModel.dispatch(LinkedDevicesIntent.ConfirmRemoval(Removal.Pending(pending)))

        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
        coVerify(exactly = 0) { linkedDevices.removePending(any(), any()) }
    }

    @Test
    fun `a confirmation for another removal does nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.UnlockStarted)

        viewModel.dispatch(LinkedDevicesIntent.ConfirmRemoval(Removal.Revoke(laptop, emptyList())))

        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
        assertThat(viewModel.state.value.unlocking).isFalse()
        assertThat(viewModel.state.value.working).isFalse()
    }

    @Test
    fun `a confirmation after the stolen box changed does nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        val shown = viewModel.state.value.removal!!
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))

        viewModel.dispatch(LinkedDevicesIntent.ConfirmRemoval(shown))

        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `the unlock prompt locks the dialog until it answers`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.dispatch(LinkedDevicesIntent.UnlockStarted)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))
        viewModel.dispatch(LinkedDevicesIntent.DismissRemoval)
        viewModel.startRevoking(laptop)

        val state = viewModel.state.value
        assertThat(state.unlocking).isTrue()
        assertThat(state.removal).isEqualTo(Removal.Revoke(tablet, listOf(laptop)))
    }

    @Test
    fun `an unlock for a pending removal is not started`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(pending)

        viewModel.dispatch(LinkedDevicesIntent.UnlockStarted)

        assertThat(viewModel.state.value.unlocking).isFalse()
    }

    @Test
    fun `a failed unlock clears the unlocking state`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.UnlockStarted)

        viewModel.dispatch(LinkedDevicesIntent.CredentialFailed)

        assertThat(viewModel.state.value.unlocking).isFalse()
        assertThat(viewModel.state.value.removal).isNull()
    }

    @Test
    fun `a credential failure while working is ignored`() = runTest {
        val gate = CompletableDeferred<RevokeResult>()
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.CredentialFailed)

        assertThat(viewModel.state.value.working).isTrue()
        assertThat(viewModel.state.value.message).isNull()
        assertThat(viewModel.state.value.removal).isNotNull()
        gate.complete(RevokeResult.Revoked)
        assertThat(viewModel.state.value.working).isFalse()
    }

    @Test
    fun `the outcome shows and the list stays locked until the reload finishes`() = runTest {
        val reload = CompletableDeferred<List<LinkedDevice>?>()
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        coEvery { linkedDevices.list("uid1") } coAnswers { reload.await() }

        viewModel.confirm()

        assertThat(viewModel.state.value.outcome).isEqualTo(RevokeOutcome(stolen = false, signOutFailed = false))
        assertThat(viewModel.state.value.working).isTrue()
        viewModel.startRevoking(laptop)
        assertThat(viewModel.state.value.removal).isNull()

        reload.complete(listOf(self, laptop))

        assertThat(viewModel.state.value.working).isFalse()
        assertThat(viewModel.state.value.devices.map { it.id }).containsExactly("self", "laptop")
    }

    @Test
    fun `a refresh while a removal is working is ignored`() = runTest {
        val gate = CompletableDeferred<RevokeResult>()
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } coAnswers { gate.await() }
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.Refresh)

        coVerify(exactly = 1) { linkedDevices.list("uid1") }
        gate.complete(RevokeResult.Revoked)
    }

    @Test
    fun `retrying a failed sign out succeeds and clears the failure`() = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.RevokedSignOutFailed
        coEvery { linkedDevices.signOutEverywhere() } returns true
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.RetrySignOut)

        assertThat(viewModel.state.value.outcome).isEqualTo(RevokeOutcome(stolen = true, signOutFailed = false))
        assertThat(viewModel.state.value.working).isFalse()
        coVerify(exactly = 1) { linkedDevices.signOutEverywhere() }
    }

    @Test
    fun `a failed sign out retry keeps the outcome and says so`() = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.RevokedSignOutFailed
        coEvery { linkedDevices.signOutEverywhere() } returns false
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.RetrySignOut)

        assertThat(viewModel.state.value.outcome)
            .isEqualTo(RevokeOutcome(stolen = true, signOutFailed = true, retryFailed = true))
        assertThat(viewModel.state.value.working).isFalse()
    }

    @Test
    fun `the sign out retry shows progress while it runs`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.RevokedSignOutFailed
        coEvery { linkedDevices.signOutEverywhere() } coAnswers { gate.await() }
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.RetrySignOut)
        viewModel.dispatch(LinkedDevicesIntent.RetrySignOut)

        assertThat(viewModel.state.value.working).isTrue()
        coVerify(exactly = 1) { linkedDevices.signOutEverywhere() }
        gate.complete(true)
        assertThat(viewModel.state.value.working).isFalse()
    }

    @Test
    fun `a retry without a failed sign out does nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.RetrySignOut)

        coVerify(exactly = 0) { linkedDevices.signOutEverywhere() }
    }

    @ParameterizedTest(name = "{0} offers a recovery code: {2}")
    @MethodSource("failures")
    fun `a failure after the rotation began offers a new recovery code`(
        result: RevokeResult,
        messageId: Int,
        reloads: Boolean,
        offersRecovery: Boolean,
    ) = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns result
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.confirm()

        assertThat(viewModel.state.value.messageOffersRecovery).isEqualTo(offersRecovery)
    }

    @Test
    fun `dismissing the message drops the recovery offer`() = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.Failed
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.DismissMessage)

        assertThat(viewModel.state.value.message).isNull()
        assertThat(viewModel.state.value.messageOffersRecovery).isFalse()
    }

    @Test
    fun `a failed unlock closes the dialog without revoking`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.dispatch(LinkedDevicesIntent.CredentialFailed)

        assertThat(viewModel.state.value.removal).isNull()
        assertThat(viewModel.state.value.messageId()).isEqualTo(R.string.devices_error_unlock)
        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a revoked device prompts for a new recovery code and reloads`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        coEvery { linkedDevices.list("uid1") } returns listOf(self, laptop)

        viewModel.confirm()

        val state = viewModel.state.value
        assertThat(state.outcome).isEqualTo(RevokeOutcome(stolen = false, signOutFailed = false))
        assertThat(state.removal).isNull()
        assertThat(state.working).isFalse()
        assertThat(state.message).isNull()
        assertThat(state.devices.map { it.id }).containsExactly("self", "laptop")
    }

    @Test
    fun `a stolen removal that signed everything out reports it`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))

        viewModel.confirm()

        assertThat(viewModel.state.value.outcome).isEqualTo(RevokeOutcome(stolen = true, signOutFailed = false))
    }

    @Test
    fun `a removal whose sign out failed says so and still prompts for a code`() = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns RevokeResult.RevokedSignOutFailed
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))

        viewModel.confirm()

        assertThat(viewModel.state.value.outcome).isEqualTo(RevokeOutcome(stolen = true, signOutFailed = true))
    }

    @ParameterizedTest(name = "{0} shows string {1}")
    @MethodSource("failures")
    fun `a failed revoke maps to its message`(result: RevokeResult, messageId: Int, reloads: Boolean) = runTest {
        coEvery { linkedDevices.revoke(any(), any(), any(), any()) } returns result
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.confirm()

        val state = viewModel.state.value
        assertThat(state.messageId()).isEqualTo(messageId)
        assertThat(state.outcome).isNull()
        assertThat(state.removal).isNull()
        assertThat(state.working).isFalse()
        coVerify(exactly = if (reloads) 2 else 1) { linkedDevices.list("uid1") }
    }

    @Test
    fun `dismissing the outcome clears it`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.DismissOutcome)

        assertThat(viewModel.state.value.outcome).isNull()
    }

    @Test
    fun `creating a recovery code clears the outcome and opens the recovery screen`() = runTest {
        val viewModel = viewModel()
        val effects = mutableListOf<LinkedDevicesEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.effect.toList(effects) }
        viewModel.startRevoking(tablet)
        viewModel.confirm()

        viewModel.dispatch(LinkedDevicesIntent.CreateRecoveryCode)

        assertThat(viewModel.state.value.outcome).isNull()
        assertThat(effects).containsExactly(LinkedDevicesEffect.OpenRecoveryCode)
    }

    @Test
    fun `removing a pending device removes it and reloads`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(pending)
        coEvery { linkedDevices.list("uid1") } returns listOf(self, tablet)

        viewModel.confirm()

        coVerify(exactly = 1) { linkedDevices.removePending("uid1", "pending") }
        coVerify(exactly = 0) { linkedDevices.revoke(any(), any(), any(), any()) }
        val state = viewModel.state.value
        assertThat(state.removal).isNull()
        assertThat(state.message).isNull()
        assertThat(state.outcome).isNull()
        assertThat(state.devices.map { it.id }).containsExactly("self", "tablet")
    }

    @Test
    fun `a pending removal that did not happen says so`() = runTest {
        coEvery { linkedDevices.removePending(any(), any()) } returns false
        val viewModel = viewModel()
        viewModel.startRevoking(pending)

        viewModel.confirm()

        assertThat(viewModel.state.value.messageId()).isEqualTo(R.string.devices_error_pending)
    }

    @Test
    fun `dismissing the dialog clears the removal`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.dispatch(LinkedDevicesIntent.DismissRemoval)

        assertThat(viewModel.state.value.removal).isNull()
    }

    @Test
    fun `a signed out user sees the load error`() = runTest {
        every { auth.getCurrentUserId() } returns null

        val viewModel = viewModel()

        assertThat(viewModel.state.value.loadFailed).isTrue()
        assertThat(viewModel.state.value.devices).isEmpty()
    }

    @Test
    fun `device text is stripped of control and direction characters and shortened`() {
        assertThat(cleanDeviceText("  Pi${Char(0x202E)}xel\u0000 9  ")).isEqualTo("Pixel 9")
        assertThat(cleanDeviceText("a".repeat(100))).isEqualTo("a".repeat(MAX_DEVICE_TEXT))
        assertThat(cleanDeviceText("   ")).isNull()
        assertThat(cleanDeviceText(null)).isNull()
    }

    private fun cp(codePoint: Int) = String(Character.toChars(codePoint))

    @Test
    fun `device text is shortened by code point and never splits a surrogate pair`() {
        val astral = cp(0x1F600)

        assertThat(cleanDeviceText("a".repeat(39) + astral + "b")).isEqualTo("a".repeat(39) + astral)
        assertThat(cleanDeviceText(astral.repeat(50))).isEqualTo(astral.repeat(MAX_DEVICE_TEXT))
    }

    @Test
    fun `device text loses supplementary format and tag characters`() {
        assertThat(cleanDeviceText("a" + cp(0xE0041) + cp(0xE0001) + "b")).isEqualTo("ab")
        assertThat(cleanDeviceText("a" + cp(0x1D173) + "b")).isEqualTo("ab")
    }

    @Test
    fun `device text loses line separators and hangul fillers`() {
        listOf(0x2028, 0x2029, 0x115F, 0x1160, 0x3164, 0xFFA0).forEach { hidden ->
            assertThat(cleanDeviceText("a" + cp(hidden) + "b")).isEqualTo("ab")
        }
    }

    @Test
    fun `device text caps runs of combining marks`() {
        val mark = cp(0x0301)

        assertThat(cleanDeviceText("e" + mark.repeat(30) + "x")).isEqualTo("e" + mark.repeat(MAX_COMBINING_RUN) + "x")
        assertThat(cleanDeviceText("e" + mark + "x" + mark + "y")).isEqualTo("e" + mark + "x" + mark + "y")
    }

    @Test
    fun `device text made only of hidden characters is blank`() {
        assertThat(cleanDeviceText(cp(0x3164) + " " + cp(0x2028))).isNull()
        assertThat(cleanDeviceText(cp(0xE0041))).isNull()
    }

    @Test
    fun `a stolen choice sticks to the open dialog`() = runTest {
        val viewModel = viewModel()
        viewModel.startRevoking(tablet)

        viewModel.dispatch(LinkedDevicesIntent.StolenChanged(true))

        assertThat((viewModel.state.value.removal as Removal.Revoke).stolen).isTrue()
        assertThat(viewModel.state.value.removal).isNotNull()
    }

    companion object {
        @JvmStatic
        fun failures(): List<Arguments> = listOf(
            Arguments.of(RevokeResult.NotCurrent, R.string.devices_error_not_current, false, false),
            Arguments.of(RevokeResult.NotFound, R.string.devices_error_not_found, true, false),
            Arguments.of(RevokeResult.RecipientsChanged, R.string.devices_error_recipients_changed, true, true),
            Arguments.of(RevokeResult.KeyTaken, R.string.devices_error_key_taken, true, true),
            Arguments.of(RevokeResult.Failed, R.string.devices_error_failed, false, true),
        )

        fun device(
            id: String,
            name: String?,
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
    }
}
