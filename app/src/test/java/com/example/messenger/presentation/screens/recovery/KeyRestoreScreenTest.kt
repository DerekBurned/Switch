package com.example.messenger.presentation.screens.recovery

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.E2eeState
import com.example.messenger.data.crypto.E2eeStatus
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlagState
import com.example.messenger.presentation.featureflag.LocalFeatureFlags
import com.example.messenger.presentation.theme.MessengerTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class KeyRestoreScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private fun render(state: E2eeState, flags: FeatureFlagState) {
        val bootstrap = mockk<E2eeBootstrap>(relaxed = true) {
            every { status } returns MutableStateFlow(E2eeStatus("uid1", state))
        }
        compose.setContent {
            CompositionLocalProvider(LocalFeatureFlags provides flags) {
                MessengerTheme {
                    KeyRestoreScreen(state = state, viewModel = KeyRestoreViewModel(bootstrap), onLogout = {})
                }
            }
        }
    }

    @Test
    fun `a device that needs keys can link with another device while linking is on`() {
        render(E2eeState.NeedsLink(hasVault = false), FeatureFlagState.defaults())

        compose.onNodeWithText("Link with another device").assertExists()
    }

    @Test
    fun `a device that is behind can link with another device while linking is on`() {
        render(E2eeState.Behind(hasVault = true), FeatureFlagState.defaults())

        compose.onNodeWithText("Link with another device").assertExists()
    }

    @Test
    fun `linking is not offered while its flag is off`() {
        render(E2eeState.NeedsLink(hasVault = true), FeatureFlagState.defaults(setOf(FeatureFlag.LINKED_DEVICES)))

        compose.onNodeWithText("Link with another device").assertDoesNotExist()
        compose.onNodeWithText("Restore").assertExists()
    }
}
