package com.example.messenger.presentation.screens.link

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.R
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.device.ApproveResult
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.device.LinkCandidate
import com.example.messenger.data.device.LinkInspection
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import com.example.messenger.testutil.MainDispatcherExtension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class ApproveLinkViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val candidate = LinkCandidate(
        LinkRequest("uid1", "123e4567-e89b-42d3-a456-426614174000", ByteArray(32) { 1 }, ByteArray(32) { 2 }),
        "Google Pixel 9",
    )
    private val linker = mockk<DeviceLinker> {
        coEvery { inspect("uid1", "code") } returns LinkInspection.Ready(candidate)
        coEvery { approve("uid1", candidate) } returns ApproveResult.Linked
    }
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" }

    private fun viewModel() = ApproveLinkViewModel(linker, auth)

    private fun scanning() = viewModel().apply { onUnlocked() }

    private fun ApproveLinkState.errorId() = (error as? UiText.StringResource)?.id

    @Test
    fun `nothing can be scanned before the phone is unlocked`() = runTest {
        val viewModel = viewModel()

        viewModel.onScanned("code")

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Unlock)
        coVerify(exactly = 0) { linker.inspect(any(), any()) }
    }

    @Test
    fun `a failed unlock stays on the unlock step with an error`() = runTest {
        val viewModel = viewModel()

        viewModel.onUnlockFailed()

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Unlock)
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.link_error_unlock)
        viewModel.onUnlocked()
        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState(step = ApproveLinkStep.Scan))
    }

    @Test
    fun `a matching code asks to confirm with the device's name`() = runTest {
        val viewModel = scanning()

        viewModel.onScanned("code")

        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState(step = ApproveLinkStep.Confirm("Google Pixel 9")))
    }

    @ParameterizedTest
    @MethodSource("refusals")
    fun `a refused code is explained and scanning pauses until asked again`(inspection: LinkInspection, message: Int) = runTest {
        coEvery { linker.inspect("uid1", "code") } returns inspection
        val viewModel = scanning()

        viewModel.onScanned("code")
        viewModel.onScanned("code")

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Scan)
        assertThat(viewModel.state.value.errorId()).isEqualTo(message)
        coVerify(exactly = 1) { linker.inspect("uid1", "code") }
        viewModel.scanAgain()
        assertThat(viewModel.state.value.error).isNull()
    }

    @Test
    fun `confirming links the device`() = runTest {
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.confirm()

        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState(step = ApproveLinkStep.Linked("Google Pixel 9")))
        coVerify(exactly = 1) { linker.approve("uid1", candidate) }
    }

    @Test
    fun `a device without the newest key goes back to scanning with the reason`() = runTest {
        coEvery { linker.approve("uid1", candidate) } returns ApproveResult.NotCurrent
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.confirm()

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Scan)
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.link_error_not_current)
        viewModel.confirm()
        coVerify(exactly = 1) { linker.approve(any(), any()) }
    }

    @Test
    fun `a send that fails can be confirmed again`() = runTest {
        coEvery { linker.approve("uid1", candidate) } returns ApproveResult.Failed
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.confirm()

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Confirm("Google Pixel 9"))
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.link_error_send)
        coEvery { linker.approve("uid1", candidate) } returns ApproveResult.Linked
        viewModel.confirm()
        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Linked("Google Pixel 9"))
    }

    @Test
    fun `cancelling the confirmation forgets the code and pauses scanning until asked again`() = runTest {
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.cancelConfirm()
        viewModel.confirm()
        viewModel.onScanned("code")

        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState(step = ApproveLinkStep.Scan, paused = true))
        assertThat(viewModel.state.value.scanning).isFalse()
        coVerify(exactly = 0) { linker.approve(any(), any()) }
        coVerify(exactly = 1) { linker.inspect(any(), any()) }
        viewModel.scanAgain()
        assertThat(viewModel.state.value.scanning).isTrue()
    }

    @Test
    fun `leaving the screen locks it again and forgets the scanned code`() = runTest {
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.lock()
        viewModel.confirm()
        viewModel.onScanned("code")

        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState())
        coVerify(exactly = 0) { linker.approve(any(), any()) }
        coVerify(exactly = 1) { linker.inspect(any(), any()) }
    }

    @Test
    fun `a code check that finishes after the screen locked does not reopen it`() = runTest {
        val inspected = CompletableDeferred<LinkInspection>()
        coEvery { linker.inspect("uid1", "code") } coAnswers { inspected.await() }
        val viewModel = scanning()
        viewModel.onScanned("code")

        viewModel.lock()
        inspected.complete(LinkInspection.Ready(candidate))

        assertThat(viewModel.state.value).isEqualTo(ApproveLinkState())
    }

    @Test
    fun `a send already under way or done is not interrupted by leaving`() = runTest {
        val approved = CompletableDeferred<ApproveResult>()
        coEvery { linker.approve("uid1", candidate) } coAnswers { approved.await() }
        val viewModel = scanning()
        viewModel.onScanned("code")
        viewModel.confirm()

        viewModel.lock()
        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Sending("Google Pixel 9"))
        approved.complete(ApproveResult.Linked)
        viewModel.lock()

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Linked("Google Pixel 9"))
    }

    @Test
    fun `a second scan or confirm while one is in flight is ignored`() = runTest {
        val inspected = CompletableDeferred<LinkInspection>()
        coEvery { linker.inspect("uid1", "code") } coAnswers { inspected.await() }
        val approved = CompletableDeferred<ApproveResult>()
        coEvery { linker.approve("uid1", candidate) } coAnswers { approved.await() }
        val viewModel = scanning()

        viewModel.onScanned("code")
        viewModel.onScanned("code")
        inspected.complete(LinkInspection.Ready(candidate))
        viewModel.confirm()
        viewModel.confirm()
        approved.complete(ApproveResult.Linked)

        coVerify(exactly = 1) { linker.inspect(any(), any()) }
        coVerify(exactly = 1) { linker.approve(any(), any()) }
    }

    @Test
    fun `nothing is checked when signed out`() = runTest {
        every { auth.getCurrentUserId() } returns null
        val viewModel = scanning()

        viewModel.onScanned("code")

        assertThat(viewModel.state.value.step).isEqualTo(ApproveLinkStep.Scan)
        coVerify(exactly = 0) { linker.inspect(any(), any()) }
    }

    companion object {
        @JvmStatic
        fun refusals() = listOf(
            Arguments.of(LinkInspection.NotALinkCode, R.string.link_error_not_a_code),
            Arguments.of(LinkInspection.OtherAccount, R.string.link_error_other_account),
            Arguments.of(LinkInspection.ThisDevice, R.string.link_error_this_device),
            Arguments.of(LinkInspection.Mismatch, R.string.link_error_mismatch),
            Arguments.of(LinkInspection.Removed, R.string.link_error_removed),
            Arguments.of(LinkInspection.LimitReached, R.string.link_error_limit),
            Arguments.of(LinkInspection.NetworkError, R.string.link_error_check),
        )
    }
}
