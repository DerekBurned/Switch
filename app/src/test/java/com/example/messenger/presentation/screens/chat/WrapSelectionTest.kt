package com.example.messenger.presentation.screens.chat

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import org.junit.jupiter.api.Test

class WrapSelectionTest {

    @Test
    fun `a middle selection is wrapped in the marker`() {
        val result = wrapSelection(TextFieldValue("hello world", TextRange(2, 7)), "**")

        assertThat(result.text).isEqualTo("he**llo w**orld")
    }

    @Test
    fun `the selection still covers the same text after wrapping`() {
        val result = wrapSelection(TextFieldValue("hello world", TextRange(2, 7)), "**")

        assertThat(result.selection).isEqualTo(TextRange(4, 9))
        assertThat(result.text.substring(result.selection.min, result.selection.max)).isEqualTo("llo w")
    }

    @Test
    fun `a backwards selection wraps the same range`() {
        val result = wrapSelection(TextFieldValue("hello world", TextRange(7, 2)), "**")

        assertThat(result.text).isEqualTo("he**llo w**orld")
        assertThat(result.selection).isEqualTo(TextRange(4, 9))
    }

    @Test
    fun `a collapsed selection leaves the value unchanged`() {
        val value = TextFieldValue("hello world", TextRange(3))

        val result = wrapSelection(value, "**")

        assertThat(result).isSameInstanceAs(value)
    }

    @Test
    fun `selecting the whole text wraps all of it`() {
        val result = wrapSelection(TextFieldValue("abc", TextRange(0, 3)), "||")

        assertThat(result.text).isEqualTo("||abc||")
        assertThat(result.selection).isEqualTo(TextRange(2, 5))
    }

    @Test
    fun `a single character marker is added on both sides`() {
        val result = wrapSelection(TextFieldValue("abc", TextRange(1, 2)), "`")

        assertThat(result.text).isEqualTo("a`b`c")
        assertThat(result.selection).isEqualTo(TextRange(2, 3))
    }

    @Test
    fun `the result carries no composition`() {
        val value = TextFieldValue("hello", TextRange(0, 5), TextRange(1, 3))

        val result = wrapSelection(value, "__")

        assertThat(result.composition).isNull()
    }
}
