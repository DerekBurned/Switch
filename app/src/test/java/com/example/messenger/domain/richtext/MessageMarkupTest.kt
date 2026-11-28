package com.example.messenger.domain.richtext

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.Test

class MessageMarkupTest {

    private val smile = Character.toChars(0x1F600).concatToString()

    private fun span(style: MarkupStyle, start: Int, end: Int) = MarkupSpan(style, start, end)

    private fun assertLiteral(raw: String) {
        val parsed = MessageMarkup.parse(raw)
        assertThat(parsed.text).isEqualTo(raw)
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `plain text has no spans`() {
        val parsed = MessageMarkup.parse("hello world")
        assertThat(parsed.text).isEqualTo("hello world")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `empty input parses to empty text`() {
        val parsed = MessageMarkup.parse("")
        assertThat(parsed.text).isEqualTo("")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `double star makes bold`() {
        val parsed = MessageMarkup.parse("**bold**")
        assertThat(parsed.text).isEqualTo("bold")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.BOLD, 0, 4))
    }

    @Test
    fun `double underscore makes italic`() {
        val parsed = MessageMarkup.parse("__it__")
        assertThat(parsed.text).isEqualTo("it")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.ITALIC, 0, 2))
    }

    @Test
    fun `double tilde makes strikethrough`() {
        val parsed = MessageMarkup.parse("~~gone~~")
        assertThat(parsed.text).isEqualTo("gone")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.STRIKETHROUGH, 0, 4))
    }

    @Test
    fun `single backtick makes monospace`() {
        val parsed = MessageMarkup.parse("`mono`")
        assertThat(parsed.text).isEqualTo("mono")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.MONOSPACE, 0, 4))
    }

    @Test
    fun `triple backtick makes a code block`() {
        val parsed = MessageMarkup.parse("```code```")
        assertThat(parsed.text).isEqualTo("code")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.CODE_BLOCK, 0, 4))
    }

    @Test
    fun `double pipe makes a spoiler`() {
        val parsed = MessageMarkup.parse("||123456||")
        assertThat(parsed.text).isEqualTo("123456")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.SPOILER, 0, 6))
        assertThat(parsed.spoilers).containsExactly(span(MarkupStyle.SPOILER, 0, 6))
    }

    @Test
    fun `span offsets index into the cleaned text`() {
        val parsed = MessageMarkup.parse("a **b** c")
        assertThat(parsed.text).isEqualTo("a b c")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.BOLD, 2, 3))
    }

    @Test
    fun `switch login code message is a lone spoiler after its prefix`() {
        val parsed = MessageMarkup.parse("Your code: ||123456||")
        assertThat(parsed.text).isEqualTo("Your code: 123456")
        assertThat(parsed.spoilers).containsExactly(span(MarkupStyle.SPOILER, 11, 17))
    }

    @Test
    fun `bold nests inside a spoiler`() {
        val parsed = MessageMarkup.parse("||a **b** c||")
        assertThat(parsed.text).isEqualTo("a b c")
        assertThat(parsed.spans).containsExactly(
            span(MarkupStyle.SPOILER, 0, 5),
            span(MarkupStyle.BOLD, 2, 3),
        )
    }

    @Test
    fun `italic nests inside bold`() {
        val parsed = MessageMarkup.parse("**a __b__ c**")
        assertThat(parsed.text).isEqualTo("a b c")
        assertThat(parsed.spans).containsExactly(
            span(MarkupStyle.BOLD, 0, 5),
            span(MarkupStyle.ITALIC, 2, 3),
        )
    }

    @Test
    fun `spans over the same range are listed outer first`() {
        val parsed = MessageMarkup.parse("**__x__**")
        assertThat(parsed.text).isEqualTo("x")
        assertThat(parsed.spans).containsExactly(
            span(MarkupStyle.BOLD, 0, 1),
            span(MarkupStyle.ITALIC, 0, 1),
        )
    }

    @Test
    fun `the same marker does not nest inside itself`() {
        val parsed = MessageMarkup.parse("**a **b** c**")
        assertThat(parsed.text).isEqualTo("a b c")
        assertThat(parsed.spans).containsExactly(
            span(MarkupStyle.BOLD, 0, 2),
            span(MarkupStyle.BOLD, 3, 5),
        )
    }

    @Test
    fun `escaped marker is literal`() {
        val parsed = MessageMarkup.parse("\\**")
        assertThat(parsed.text).isEqualTo("**")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `escaping both opener and closer disables the span`() {
        val parsed = MessageMarkup.parse("\\*\\*bold\\*\\*")
        assertThat(parsed.text).isEqualTo("**bold**")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `double backslash yields a single backslash`() {
        val parsed = MessageMarkup.parse("a\\\\b")
        assertThat(parsed.text).isEqualTo("a\\b")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `escaped backslash does not escape the following marker`() {
        val parsed = MessageMarkup.parse("\\\\**b**")
        assertThat(parsed.text).isEqualTo("\\b")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.BOLD, 1, 2))
    }

    @Test
    fun `backslash before a non marker character is kept`() {
        val parsed = MessageMarkup.parse("C:\\dir")
        assertThat(parsed.text).isEqualTo("C:\\dir")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `trailing backslash is kept`() {
        val parsed = MessageMarkup.parse("end\\")
        assertThat(parsed.text).isEqualTo("end\\")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `escaped closer leaves the opener unclosed`() {
        val parsed = MessageMarkup.parse("**a\\**")
        assertThat(parsed.text).isEqualTo("**a**")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `unclosed bold renders literally`() {
        assertLiteral("**bold")
    }

    @Test
    fun `unclosed italic renders literally`() {
        assertLiteral("__it")
    }

    @Test
    fun `unclosed strikethrough renders literally`() {
        assertLiteral("~~gone")
    }

    @Test
    fun `unclosed monospace renders literally`() {
        assertLiteral("`mono")
    }

    @Test
    fun `unclosed code block renders literally`() {
        assertLiteral("```code")
    }

    @Test
    fun `unclosed spoiler renders literally through parse`() {
        assertLiteral("||secret")
    }

    @Test
    fun `lone single marker characters render literally`() {
        assertLiteral("a * b _ c ~ d | e")
    }

    @Test
    fun `empty marker pairs render literally`() {
        assertLiteral("****")
        assertLiteral("||||")
    }

    @Test
    fun `markers inside monospace stay literal`() {
        val parsed = MessageMarkup.parse("`a**b**c`")
        assertThat(parsed.text).isEqualTo("a**b**c")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.MONOSPACE, 0, 7))
    }

    @Test
    fun `markers inside a code block stay literal`() {
        val parsed = MessageMarkup.parse("```a||b||c```")
        assertThat(parsed.text).isEqualTo("a||b||c")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.CODE_BLOCK, 0, 7))
    }

    @Test
    fun `escaped backtick inside monospace resolves`() {
        val parsed = MessageMarkup.parse("`a\\`b`")
        assertThat(parsed.text).isEqualTo("a`b")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.MONOSPACE, 0, 3))
    }

    @Test
    fun `single backtick inside a code block is content`() {
        val parsed = MessageMarkup.parse("```a`b```")
        assertThat(parsed.text).isEqualTo("a`b")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.CODE_BLOCK, 0, 3))
    }

    @Test
    fun `triple backtick wins over single backtick`() {
        val parsed = MessageMarkup.parse("```x```")
        assertThat(parsed.text).isEqualTo("x")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.CODE_BLOCK, 0, 1))
    }

    @Test
    fun `closing marker is found past a nested code region`() {
        val parsed = MessageMarkup.parse("**bold `x**y` done**")
        assertThat(parsed.text).isEqualTo("bold x**y done")
        assertThat(parsed.spans).containsExactly(
            span(MarkupStyle.BOLD, 0, 14),
            span(MarkupStyle.MONOSPACE, 5, 9),
        )
    }

    @Test
    fun `an unclosed backtick does not hide a closing marker`() {
        val parsed = MessageMarkup.parse("**a `b** c")
        assertThat(parsed.text).isEqualTo("a `b c")
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.BOLD, 0, 4))
    }

    @Test
    fun `emoji inside bold survives intact`() {
        val parsed = MessageMarkup.parse("**" + smile + "**")
        assertThat(parsed.text).isEqualTo(smile)
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.BOLD, 0, 2))
    }

    @Test
    fun `emoji adjacent to a spoiler is not split`() {
        val parsed = MessageMarkup.parse(smile + "||1||" + smile)
        assertThat(parsed.text).isEqualTo(smile + "1" + smile)
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.SPOILER, 2, 3))
    }

    @Test
    fun `emoji inside monospace survives intact`() {
        val parsed = MessageMarkup.parse("`" + smile + smile + "`")
        assertThat(parsed.text).isEqualTo(smile + smile)
        assertThat(parsed.spans).containsExactly(span(MarkupStyle.MONOSPACE, 0, 4))
    }

    @Test
    fun `emoji next to an unclosed marker survives intact`() {
        val parsed = MessageMarkup.parse(smile + "**x")
        assertThat(parsed.text).isEqualTo(smile + "**x")
        assertThat(parsed.spans).isEmpty()
    }

    @Test
    fun `multiple spoilers are all listed`() {
        val parsed = MessageMarkup.parse("||a|| and ||b||")
        assertThat(parsed.text).isEqualTo("a and b")
        assertThat(parsed.spoilers).containsExactly(
            span(MarkupStyle.SPOILER, 0, 1),
            span(MarkupStyle.SPOILER, 6, 7),
        )
    }

    @Test
    fun `spoiler inside bold is listed`() {
        val parsed = MessageMarkup.parse("**a ||b||**")
        assertThat(parsed.spoilers).containsExactly(span(MarkupStyle.SPOILER, 2, 3))
    }

    @Test
    fun `spoilers lists only outermost spoiler spans`() {
        val parsed = ParsedMessage(
            "abcdef",
            listOf(
                span(MarkupStyle.SPOILER, 0, 5),
                span(MarkupStyle.SPOILER, 1, 3),
                span(MarkupStyle.BOLD, 0, 2),
                span(MarkupStyle.SPOILER, 5, 6),
            ),
        )
        assertThat(parsed.spoilers).containsExactly(
            span(MarkupStyle.SPOILER, 0, 5),
            span(MarkupStyle.SPOILER, 5, 6),
        )
    }

    @Test
    fun `strip removes bold markers`() {
        assertThat(MessageMarkup.strip("**b**")).isEqualTo("b")
    }

    @Test
    fun `strip removes italic markers`() {
        assertThat(MessageMarkup.strip("__i__")).isEqualTo("i")
    }

    @Test
    fun `strip removes strikethrough markers`() {
        assertThat(MessageMarkup.strip("~~s~~")).isEqualTo("s")
    }

    @Test
    fun `strip removes monospace markers`() {
        assertThat(MessageMarkup.strip("`m`")).isEqualTo("m")
    }

    @Test
    fun `strip removes code block markers`() {
        assertThat(MessageMarkup.strip("```c```")).isEqualTo("c")
    }

    @Test
    fun `strip leaves plain text alone`() {
        assertThat(MessageMarkup.strip("hello")).isEqualTo("hello")
    }

    @Test
    fun `strip resolves escapes`() {
        assertThat(MessageMarkup.strip("\\**a")).isEqualTo("**a")
    }

    @Test
    fun `strip replaces a spoiler with the placeholder`() {
        assertThat(MessageMarkup.strip("code ||123|| ok")).isEqualTo("code ***** ok")
    }

    @Test
    fun `strip replaces a lone spoiler`() {
        assertThat(MessageMarkup.strip("||secret||")).isEqualTo("*****")
    }

    @Test
    fun `strip replaces several spoilers`() {
        assertThat(MessageMarkup.strip("||a|| and ||bb||")).isEqualTo("***** and *****")
    }

    @Test
    fun `strip honours a custom placeholder`() {
        assertThat(MessageMarkup.strip("||a||", "[hidden]")).isEqualTo("[hidden]")
    }

    @Test
    fun `strip hides a spoiler nested in bold`() {
        assertThat(MessageMarkup.strip("**||a||**")).isEqualTo("*****")
    }

    @Test
    fun `stripTruncated hides an unclosed spoiler opener`() {
        assertThat(MessageMarkup.stripTruncated("||secret")).isEqualTo("*****")
    }

    @Test
    fun `stripTruncated keeps text before an unclosed spoiler opener`() {
        assertThat(MessageMarkup.stripTruncated("hi ||secret")).isEqualTo("hi *****")
    }

    @Test
    fun `stripTruncated hides closed and unclosed spoilers together`() {
        assertThat(MessageMarkup.stripTruncated("||a|| x ||b")).isEqualTo("***** x *****")
    }

    @Test
    fun `strip keeps an unclosed spoiler opener literal`() {
        assertThat(MessageMarkup.strip("if a || b then c")).isEqualTo("if a || b then c")
    }

    @Test
    fun `strip still replaces closed spoilers beside a lone pipe pair`() {
        assertThat(MessageMarkup.strip("||x|| and a || b")).isEqualTo("***** and a || b")
    }

    @Test
    fun `stripTruncated does not hide an escaped pipe pair`() {
        assertThat(MessageMarkup.stripTruncated("\\||secret")).isEqualTo("||secret")
    }

    @Test
    fun `strip does not hide an escaped pipe pair`() {
        assertThat(MessageMarkup.strip("\\||secret")).isEqualTo("||secret")
    }

    @Test
    fun `strip does not hide pipes inside monospace`() {
        assertThat(MessageMarkup.strip("`||x`")).isEqualTo("||x")
    }

    @Test
    fun `stripTruncated of a truncated snippet leaks nothing`() {
        val raw = "Code: ||" + "9".repeat(192)
        assertThat(raw.length).isEqualTo(200)
        assertThat(MessageMarkup.stripTruncated(raw)).isEqualTo("Code: *****")
    }

    @Test
    fun `stripTruncated of a snippet cut mid spoiler keeps only the prefix`() {
        val raw = "x".repeat(10) + "||" + "1".repeat(188)
        assertThat(raw.length).isEqualTo(200)
        assertThat(MessageMarkup.stripTruncated(raw)).isEqualTo("x".repeat(10) + "*****")
    }
}
