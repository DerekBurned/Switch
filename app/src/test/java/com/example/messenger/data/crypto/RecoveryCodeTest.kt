package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.matches
import org.junit.jupiter.api.Test

class RecoveryCodeTest {

    @Test
    fun `formatted code is seven groups of four from the Crockford alphabet`() {
        val formatted = RecoveryCode.generate().formatted

        assertThat(formatted).matches(Regex("^([0-9A-HJKMNP-TV-Z]{4}-){6}[0-9A-HJKMNP-TV-Z]{4}$"))
    }

    @Test
    fun `parsing the formatted code returns the same secret`() {
        val code = RecoveryCode.generate()

        assertThat(RecoveryCode.parse(code.formatted)).isEqualTo(code)
    }

    @Test
    fun `parsing ignores case, spaces and dashes`() {
        val code = RecoveryCode.generate()
        val messy = code.formatted.lowercase().replace("-", " ").let { "  $it  " }
        val compact = code.formatted.replace("-", "")

        assertThat(RecoveryCode.parse(messy)).isEqualTo(code)
        assertThat(RecoveryCode.parse(compact)).isEqualTo(code)
    }

    @Test
    fun `ambiguous letters map to digits`() {
        val code = codeContaining('0', '1')
        val swapped = code.formatted
            .replaceFirst('0', 'O')
            .replaceFirst('1', 'l')
            .replaceFirst('1', 'I')

        assertThat(RecoveryCode.parse(swapped)).isEqualTo(code)
    }

    @Test
    fun `a single typo is rejected by the check symbols`() {
        val code = RecoveryCode.fromBytes(ByteArray(RecoveryCode.SECRET_SIZE) { it.toByte() })!!
        val chars = code.formatted.replace("-", "").toCharArray()
        chars[5] = if (chars[5] == 'A') 'B' else 'A'

        assertThat(RecoveryCode.parse(code.formatted)).isEqualTo(code)
        assertThat(RecoveryCode.parse(String(chars))).isNull()
    }

    @Test
    fun `wrong length and foreign characters are rejected`() {
        val compact = RecoveryCode.generate().formatted.replace("-", "")

        assertThat(RecoveryCode.parse(compact.dropLast(1))).isNull()
        assertThat(RecoveryCode.parse(compact + "0")).isNull()
        assertThat(RecoveryCode.parse(compact.replaceRange(3, 4, "U"))).isNull()
        assertThat(RecoveryCode.parse("")).isNull()
    }

    @Test
    fun `generated codes differ and never print the secret`() {
        val a = RecoveryCode.generate()
        val b = RecoveryCode.generate()

        assertThat(a).isNotEqualTo(b)
        assertThat(a.toString()).isEqualTo("RecoveryCode(****)")
    }

    private fun codeContaining(vararg required: Char): RecoveryCode {
        repeat(10_000) {
            val code = RecoveryCode.generate()
            val body = code.formatted.replace("-", "")
            if (required.all { body.count { c -> c == it } >= 2 }) return code
        }
        error("no code containing ${required.toList()} found")
    }
}
