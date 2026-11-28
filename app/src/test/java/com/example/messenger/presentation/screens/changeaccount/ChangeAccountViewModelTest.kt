package com.example.messenger.presentation.screens.changeaccount

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.model.User
import com.example.messenger.domain.usecase.auth.GetCurrentUserUseCase
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.fakes.FakeAuthRepository
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class ChangeAccountViewModelTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val authRepository = FakeAuthRepository().apply { loggedInUser = User(id = "me") }
    private val featureFlags = FakeFeatureFlags()

    private fun createViewModel() = ChangeAccountViewModel(
        getCurrentUserUseCase = GetCurrentUserUseCase(authRepository),
        featureFlags = featureFlags,
    )

    @Test
    fun `the signed-in account starts selected`() {
        assertThat(createViewModel().uiState.value.currentAccountId).isEqualTo("me")
    }

    @Test
    fun `another account can be selected while switching is on`() {
        val viewModel = createViewModel()

        viewModel.selectAccount("other")

        assertThat(viewModel.uiState.value.currentAccountId).isEqualTo("other")
    }

    @Test
    fun `selecting another account is refused while switching is off`() {
        featureFlags.setOff(FeatureFlag.ACCOUNTS_SWITCH)
        val viewModel = createViewModel()

        viewModel.selectAccount("other")

        assertThat(viewModel.uiState.value.currentAccountId).isEqualTo("me")
    }
}
