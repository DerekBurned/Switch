package com.example.messenger.presentation.components.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.sp
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import com.example.messenger.presentation.theme.MessengerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RichMessageTextTest {

    @get:Rule
    val compose = createComposeRule()

    private val hiddenPhrase = "Spoiler, double tap to reveal"

    private fun render(raw: String) {
        compose.setContent {
            MessengerTheme {
                RichMessageText(
                    raw = raw,
                    messageKey = "m1",
                    color = Color.Black,
                    fontSize = 15.sp,
                )
            }
        }
    }

    private val describedNode = SemanticsMatcher("has a content description") {
        it.config.contains(SemanticsProperties.ContentDescription)
    }

    private fun description(): String =
        compose.onNode(describedNode).fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription]
            .joinToString(" ")

    @Test
    fun `a hidden spoiler is announced and its text is not exposed`() {
        render("code ||123456|| now")

        assertThat(description()).contains(hiddenPhrase)
        assertThat(description()).doesNotContain("123456")
        assertThat(description()).isEqualTo("code $hiddenPhrase now")
    }

    @Test
    fun `the click action reveals the spoiler text`() {
        render("code ||123456|| now")

        compose.onNode(describedNode).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()

        assertThat(description()).isEqualTo("code 123456 now")
        assertThat(description()).doesNotContain(hiddenPhrase)
    }

    @Test
    fun `every hidden spoiler is announced separately`() {
        render("||alpha|| and ||beta||")

        val parts = description().split(hiddenPhrase)

        assertThat(parts.size - 1).isEqualTo(2)
        assertThat(description()).doesNotContain("alpha")
        assertThat(description()).doesNotContain("beta")
    }

    @Test
    fun `formatted text without a spoiler shows the stripped text`() {
        render("**bold** text")

        compose.onNodeWithText("bold text").assertExists()
    }

    @Test
    fun `markers are never displayed for a formatted message`() {
        render("**bold** __italic__ ~~gone~~")

        compose.onNodeWithText("bold italic gone").assertExists()
        compose.onNodeWithText("**", substring = true).assertDoesNotExist()
        compose.onNodeWithText("__", substring = true).assertDoesNotExist()
        compose.onNodeWithText("~~", substring = true).assertDoesNotExist()
    }
}
