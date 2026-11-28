package com.example.messenger.presentation.screens.settings.appearance

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.example.messenger.presentation.theme.AppBackgrounds
import com.example.messenger.presentation.theme.MessengerTheme
import com.example.messenger.presentation.theme.model.SavedWallpaper
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WallpaperGridTest {

    @get:Rule
    val compose = createComposeRule()

    private val beach = SavedWallpaper(id = "w1", name = "Beach")
    private val applied = mutableListOf<SavedWallpaper>()
    private val renamed = mutableListOf<SavedWallpaper>()
    private val deleted = mutableListOf<SavedWallpaper>()
    private var addClicks = 0

    private fun render(customEnabled: Boolean) {
        compose.setContent {
            MessengerTheme {
                WallpaperGrid(
                    presets = AppBackgrounds,
                    saved = listOf(beach),
                    selectedKey = AppBackgrounds.first().key,
                    isDark = false,
                    onSelectPreset = {},
                    onSelectSaved = { applied += it },
                    onAdd = { addClicks++ },
                    onRename = { renamed += it },
                    onDelete = { deleted += it },
                    customEnabled = customEnabled,
                )
            }
        }
    }

    @Test
    fun `with custom wallpapers off, saved wallpapers stay visible and selectable`() {
        render(customEnabled = false)

        compose.onNodeWithText("Beach").assertExists()
        compose.onNodeWithContentDescription("Beach").performClick()

        assertThat(applied).containsExactly(beach)
    }

    @Test
    fun `with custom wallpapers off, there is no Add tile`() {
        render(customEnabled = false)

        compose.onNodeWithText("Add").assertDoesNotExist()
        compose.onNodeWithContentDescription("Add wallpaper from gallery").assertDoesNotExist()
    }

    @Test
    fun `with custom wallpapers off, long-pressing a saved wallpaper opens no rename or delete menu`() {
        render(customEnabled = false)

        compose.onNodeWithContentDescription("Beach")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
            .performTouchInput { longClick() }

        compose.onNodeWithText("Rename").assertDoesNotExist()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        assertThat(renamed).isEmpty()
        assertThat(deleted).isEmpty()
    }

    @Test
    fun `with custom wallpapers on, the Add tile and the rename and delete menu are offered`() {
        render(customEnabled = true)

        compose.onNodeWithContentDescription("Add wallpaper from gallery").performClick()
        compose.onNodeWithContentDescription("Beach").performTouchInput { longClick() }
        compose.onNodeWithText("Delete").assertExists()
        compose.onNodeWithText("Rename").performClick()

        assertThat(addClicks).isEqualTo(1)
        assertThat(renamed).containsExactly(beach)
    }
}
