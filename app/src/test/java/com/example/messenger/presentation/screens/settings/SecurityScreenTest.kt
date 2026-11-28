package com.example.messenger.presentation.screens.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlagState
import com.example.messenger.presentation.featureflag.LocalFeatureFlags
import com.example.messenger.presentation.theme.MessengerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecurityScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private fun render(flags: FeatureFlagState) {
        compose.setContent {
            CompositionLocalProvider(LocalFeatureFlags provides flags) {
                MessengerTheme {
                    SecurityScreen(onBack = {})
                }
            }
        }
    }

    @Test
    fun `placeholder rows are hidden while their flag is off`() {
        render(FeatureFlagState.defaults(setOf(FeatureFlag.SETTINGS_SECURITY_PLACEHOLDERS)))

        compose.onNodeWithText("Recovery code").assertExists()
        compose.onNodeWithText("Two-step verification").assertDoesNotExist()
        compose.onNodeWithText("Passcode lock").assertDoesNotExist()
        compose.onNodeWithText("Active sessions").assertDoesNotExist()
    }

    @Test
    fun `linking a new device is offered while linking is on`() {
        render(FeatureFlagState.defaults())

        compose.onNodeWithText("Link a new device").assertExists()
    }

    @Test
    fun `linking a new device is not offered while linking is off`() {
        render(FeatureFlagState.defaults(setOf(FeatureFlag.LINKED_DEVICES)))

        compose.onNodeWithText("Link a new device").assertDoesNotExist()
        compose.onNodeWithText("Recovery code").assertExists()
    }

    @Test
    fun `linked devices replaces active sessions while linking is on`() {
        render(FeatureFlagState.defaults())

        compose.onNodeWithText("Linked devices").assertExists()
        compose.onNodeWithText("Active sessions").assertDoesNotExist()
    }

    @Test
    fun `linked devices is not offered while linking is off`() {
        render(FeatureFlagState.defaults(setOf(FeatureFlag.LINKED_DEVICES)))

        compose.onNodeWithText("Linked devices").assertDoesNotExist()
        compose.onNodeWithText("Active sessions").assertExists()
    }

    @Test
    fun `placeholder rows show while their flag is on`() {
        render(FeatureFlagState.defaults())

        compose.onNodeWithText("Recovery code").assertExists()
        compose.onNodeWithText("Two-step verification").assertExists()
    }
}
