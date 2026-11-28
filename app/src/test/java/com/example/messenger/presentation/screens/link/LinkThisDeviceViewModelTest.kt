package com.example.messenger.presentation.screens.link

import android.util.Log
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.R
import com.example.messenger.data.crypto.LinkQr
import com.example.messenger.data.crypto.LinkRequest
import com.example.messenger.data.crypto.LinkResult
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import com.example.messenger.testutil.MainDispatcherExtension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.io.IOException

class LinkThisDeviceViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val request = LinkRequest("uid1", "123e4567-e89b-42d3-a456-426614174000", ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val linker = mockk<DeviceLinker> {
        coEvery { beginLink("uid1") } returns request
        coEvery { awaitLink(request) } coAnswers { awaitCancellation() }
    }
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "uid1" }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun viewModel() = LinkThisDeviceViewModel(linker, auth)

    private fun LinkThisDeviceState.errorId() = (error as? UiText.StringResource)?.id

    @Test
    fun `starting shows the link code while waiting for the other device`() = runTest {
        val viewModel = viewModel()

        viewModel.start()

        assertThat(viewModel.state.value.qrText).isEqualTo(LinkQr.encode(request))
        assertThat(viewModel.state.value.error).isNull()
    }

    @Test
    fun `the code is not shown before the row is written`() = runTest {
        val written = CompletableDeferred<LinkRequest>()
        coEvery { linker.beginLink("uid1") } coAnswers { written.await() }
        val viewModel = viewModel()

        viewModel.start()

        assertThat(viewModel.state.value.preparing).isTrue()
        assertThat(viewModel.state.value.qrText).isNull()
        written.complete(request)
        assertThat(viewModel.state.value.qrText).isEqualTo(LinkQr.encode(request))
    }

    @Test
    fun `a linked device clears the code`() = runTest {
        coEvery { linker.awaitLink(request) } returns LinkResult.Linked
        val viewModel = viewModel()

        viewModel.start()

        assertThat(viewModel.state.value).isEqualTo(LinkThisDeviceState())
    }

    @Test
    fun `a keyring that is no longer the newest asks for a new code`() = runTest {
        coEvery { linker.awaitLink(request) } returns LinkResult.Outdated
        val viewModel = viewModel()

        viewModel.start()

        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.link_error_outdated)
        assertThat(viewModel.state.value.qrText).isNull()
    }

    @Test
    fun `a failed or broken wait shows the receive error`() = runTest {
        coEvery { linker.awaitLink(request) } returns LinkResult.Failed
        val failed = viewModel().apply { start() }
        coEvery { linker.awaitLink(request) } throws IOException("listener failed")
        val broken = viewModel().apply { start() }

        assertThat(failed.state.value.errorId()).isEqualTo(R.string.link_error_receive)
        assertThat(broken.state.value.errorId()).isEqualTo(R.string.link_error_receive)
    }

    @Test
    fun `a code that cannot be prepared shows the prepare error`() = runTest {
        coEvery { linker.beginLink("uid1") } throws IOException("offline")
        val viewModel = viewModel()

        viewModel.start()

        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.link_error_prepare)
        coVerify(exactly = 0) { linker.awaitLink(any()) }
    }

    @Test
    fun `starting again while waiting does not begin a second link`() = runTest {
        val viewModel = viewModel()

        viewModel.start()
        viewModel.start()

        coVerify(exactly = 1) { linker.beginLink("uid1") }
    }

    @Test
    fun `stopping ends the wait, clears the code and lets a new link start`() = runTest {
        val viewModel = viewModel()
        viewModel.start()

        viewModel.stop()

        assertThat(viewModel.state.value).isEqualTo(LinkThisDeviceState())
        viewModel.start()
        coVerify(exactly = 2) { linker.beginLink("uid1") }
    }

    @Test
    fun `nothing starts when signed out`() = runTest {
        every { auth.getCurrentUserId() } returns null
        val viewModel = viewModel()

        viewModel.start()

        coVerify(exactly = 0) { linker.beginLink(any()) }
        assertThat(viewModel.state.value).isEqualTo(LinkThisDeviceState())
    }
}
