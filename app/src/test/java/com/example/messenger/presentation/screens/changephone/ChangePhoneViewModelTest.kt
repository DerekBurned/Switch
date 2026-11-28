package com.example.messenger.presentation.screens.changephone

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.R
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.domain.model.PhoneNumber
import com.example.messenger.presentation.base.UiText
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeUserRepository
import com.example.messenger.util.VerificationResult
import com.google.firebase.auth.PhoneAuthCredential
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.io.IOException

class ChangePhoneViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val authService = mockk<FirebaseAuthService> {
        every { getUserPhoneNumber() } returns "+12025550123"
    }
    private val userRepository = FakeUserRepository()
    private val activity = mockk<Activity>()
    private val credential = mockk<PhoneAuthCredential>()

    private fun createViewModel(
        saved: Map<String, Any?> = mapOf("change_phone_new_iso" to "US"),
        handle: SavedStateHandle = SavedStateHandle(saved),
    ) = ChangePhoneViewModel(
        firebaseAuthService = authService,
        userRepository = userRepository,
        savedStateHandle = handle,
    )

    private fun ChangePhoneUiState.errorId(): Int? = (error as? UiText.StringResource)?.id

    private val newPhoneProfileUpdate =
        mapOf<String, Any>("phoneNumber" to PhoneNumber(countryCode = "+1", number = "2025550199"))

    private fun enterNewHandle() = SavedStateHandle(
        mapOf(
            "change_phone_step" to "ENTER_NEW",
            "change_phone_new_iso" to "US",
            "change_phone_new_number" to "2025550199",
            "change_phone_reauth_at" to System.currentTimeMillis(),
        ),
    )

    private fun viewModelWithNewCodeEntered(
        handle: SavedStateHandle = enterNewHandle(),
    ): ChangePhoneViewModel {
        coEvery { authService.sendVerificationCode("+12025550199", activity) } returns
            Result.success(VerificationResult.CodeSent("new-vid"))
        every { authService.verifyCode("654321", "new-vid") } returns Result.success(credential)
        coEvery { authService.updatePhoneNumber(credential) } returns Result.success(Unit)
        val viewModel = createViewModel(handle = handle)
        viewModel.dispatch(ChangePhoneIntent.SendCodeToNewPhone(activity))
        viewModel.dispatch(ChangePhoneIntent.OtpChange("654321"))
        return viewModel
    }

    @Test
    fun `blank current number shows the no-number-on-file error`() = runTest {
        every { authService.getUserPhoneNumber() } returns null
        val viewModel = createViewModel()

        viewModel.dispatch(ChangePhoneIntent.SendCodeToCurrentPhone(activity))

        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.change_phone_error_no_number_on_file)
    }

    @Test
    fun `verified current number moves to ENTER_NEW`() = runTest {
        coEvery { authService.sendVerificationCode("+12025550123", activity) } returns
            Result.success(VerificationResult.CodeSent("vid"))
        every { authService.verifyCode("123456", "vid") } returns Result.success(credential)
        coEvery { authService.reauthenticateWithPhone(credential) } returns Result.success(Unit)
        val viewModel = createViewModel()

        viewModel.dispatch(ChangePhoneIntent.SendCodeToCurrentPhone(activity))
        assertThat(viewModel.state.value.step).isEqualTo(ChangePhoneStep.VERIFY_CURRENT)
        viewModel.dispatch(ChangePhoneIntent.OtpChange("123456"))
        viewModel.dispatch(ChangePhoneIntent.VerifyCurrentOtp)

        assertThat(viewModel.state.value.step).isEqualTo(ChangePhoneStep.ENTER_NEW)
        assertThat(viewModel.state.value.otp).isEqualTo("")
    }

    @Test
    fun `non-digits are stripped from the new number`() = runTest {
        val viewModel = createViewModel()

        viewModel.dispatch(ChangePhoneIntent.NewNumberChange("(202) 555-01x23"))

        assertThat(viewModel.state.value.newNationalNumber).isEqualTo("2025550123")
    }

    @Test
    fun `an invalid new number is rejected before any code is sent`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChangePhoneIntent.NewNumberChange("12"))

        viewModel.dispatch(ChangePhoneIntent.SendCodeToNewPhone(activity))

        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.change_phone_error_invalid_number)
        coVerify(exactly = 0) { authService.sendVerificationCode(any(), any()) }
    }

    @Test
    fun `a re-auth older than 3 minutes sends the user back to confirm`() = runTest {
        val viewModel = createViewModel(
            mapOf(
                "change_phone_step" to "ENTER_NEW",
                "change_phone_new_iso" to "US",
                "change_phone_new_number" to "2025550199",
                "change_phone_reauth_at" to System.currentTimeMillis() - 180_001,
            ),
        )

        viewModel.dispatch(ChangePhoneIntent.SendCodeToNewPhone(activity))

        assertThat(viewModel.state.value.step).isEqualTo(ChangePhoneStep.CONFIRM_CURRENT)
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.change_phone_error_reauth_expired)
        coVerify(exactly = 0) { authService.sendVerificationCode(any(), any()) }
    }

    @Test
    fun `a verified new number is saved to the profile and emits Done`() = runTest {
        val viewModel = viewModelWithNewCodeEntered()

        viewModel.effect.test {
            viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)

            assertThat(awaitItem()).isEqualTo(ChangePhoneEffect.Done)
        }
        assertThat(userRepository.lastProfileUpdate).isEqualTo(newPhoneProfileUpdate)
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `a failed profile write shows the retry error instead of emitting Done`() = runTest {
        userRepository.failWith = IOException("offline")
        val viewModel = viewModelWithNewCodeEntered()

        viewModel.effect.test {
            viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)

            expectNoEvents()
        }
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.change_phone_error_profile_update_failed)
        assertThat(viewModel.state.value.profileSyncPending).isTrue()
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `retry after a failed profile write saves the number and emits Done without a new code`() = runTest {
        userRepository.failWith = IOException("offline")
        val viewModel = viewModelWithNewCodeEntered()
        viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)
        userRepository.failWith = null

        viewModel.effect.test {
            viewModel.dispatch(ChangePhoneIntent.RetryProfileUpdate)

            assertThat(awaitItem()).isEqualTo(ChangePhoneEffect.Done)
        }
        assertThat(userRepository.lastProfileUpdate).isEqualTo(newPhoneProfileUpdate)
        assertThat(viewModel.state.value.error).isNull()
        assertThat(viewModel.state.value.profileSyncPending).isFalse()
        coVerify(exactly = 1) { authService.sendVerificationCode(any(), any()) }
        coVerify(exactly = 1) { authService.updatePhoneNumber(any()) }
    }

    @Test
    fun `retry shows loading until the profile write finishes`() = runTest {
        userRepository.failWith = IOException("offline")
        val viewModel = viewModelWithNewCodeEntered()
        viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)
        userRepository.failWith = null
        val gate = CompletableDeferred<Unit>()
        userRepository.profileUpdateGate = gate

        viewModel.dispatch(ChangePhoneIntent.RetryProfileUpdate)

        assertThat(viewModel.state.value.isLoading).isTrue()
        assertThat(viewModel.state.value.error).isNull()
        gate.complete(Unit)
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `a successful retry clears the saved retry state`() = runTest {
        val handle = enterNewHandle()
        userRepository.failWith = IOException("offline")
        val viewModel = viewModelWithNewCodeEntered(handle)
        viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)
        userRepository.failWith = null
        viewModel.dispatch(ChangePhoneIntent.RetryProfileUpdate)

        val restored = createViewModel(handle = handle)

        assertThat(restored.state.value.profileSyncPending).isFalse()
        assertThat(restored.state.value.error).isNull()
    }

    @Test
    fun `a failed auth update shows the update error and skips the profile write`() = runTest {
        val viewModel = viewModelWithNewCodeEntered()
        coEvery { authService.updatePhoneNumber(credential) } returns Result.failure(IOException())

        viewModel.effect.test {
            viewModel.dispatch(ChangePhoneIntent.VerifyNewOtp)

            expectNoEvents()
        }
        assertThat(viewModel.state.value.errorId()).isEqualTo(R.string.change_phone_error_update_failed)
        assertThat(viewModel.state.value.profileSyncPending).isFalse()
        assertThat(userRepository.lastProfileUpdate).isNull()
    }

    @Test
    fun `retry without a pending profile write does nothing`() = runTest {
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.dispatch(ChangePhoneIntent.RetryProfileUpdate)

            expectNoEvents()
        }
        assertThat(userRepository.lastProfileUpdate).isNull()
    }

    @Test
    fun `a pending profile write survives process death and can be retried`() = runTest {
        val handle = enterNewHandle()
        userRepository.failWith = IOException("offline")
        viewModelWithNewCodeEntered(handle).dispatch(ChangePhoneIntent.VerifyNewOtp)
        userRepository.failWith = null

        val restored = createViewModel(handle = handle)

        assertThat(restored.state.value.profileSyncPending).isTrue()
        assertThat(restored.state.value.errorId()).isEqualTo(R.string.change_phone_error_profile_update_failed)
        restored.effect.test {
            restored.dispatch(ChangePhoneIntent.RetryProfileUpdate)

            assertThat(awaitItem()).isEqualTo(ChangePhoneEffect.Done)
        }
        assertThat(userRepository.lastProfileUpdate).isEqualTo(newPhoneProfileUpdate)
    }

    @Test
    fun `step survives process death`() = runTest {
        val viewModel = createViewModel(mapOf("change_phone_step" to "VERIFY_NEW"))

        assertThat(viewModel.state.value.step).isEqualTo(ChangePhoneStep.VERIFY_NEW)
    }

    @Test
    fun `go back from VERIFY_NEW returns to ENTER_NEW`() = runTest {
        val viewModel = createViewModel(mapOf("change_phone_step" to "VERIFY_NEW"))

        viewModel.dispatch(ChangePhoneIntent.GoBack)

        assertThat(viewModel.state.value.step).isEqualTo(ChangePhoneStep.ENTER_NEW)
    }
}
