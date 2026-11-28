package com.example.messenger.domain.richtext

enum class MarkupStyle { BOLD, ITALIC, STRIKETHROUGH, MONOSPACE, CODE_BLOCK, SPOILER }

data class MarkupSpan(val style: MarkupStyle, val start: Int, val end: Int)

data class ParsedMessage(val text: String, val spans: List<MarkupSpan>) {
    val spoilers: List<MarkupSpan>
        get() {
            var lastEnd = -1
            val result = mutableListOf<MarkupSpan>()
            spans
                .filter { it.style == MarkupStyle.SPOILER }
                .sortedWith(compareBy<MarkupSpan> { it.start }.thenByDescending { it.end })
                .forEach { span ->
                    if (span.start >= lastEnd) {
                        result.add(span)
                        lastEnd = span.end
                    }
                }
            return result
        }
}

object MessageMarkup {
    const val SPOILER_PLACEHOLDER = "*****"

    fun parse(raw: String): ParsedMessage {
        val scanner = Scanner(raw)
        scanner.run()
        return scanner.result()
    }

    fun strip(raw: String, spoilerPlaceholder: String = SPOILER_PLACEHOLDER): String =
        hide(raw, spoilerPlaceholder, cutAtUnclosed = false)

    fun stripTruncated(raw: String, spoilerPlaceholder: String = SPOILER_PLACEHOLDER): String =
        hide(raw, spoilerPlaceholder, cutAtUnclosed = true)

    private fun hide(raw: String, spoilerPlaceholder: String, cutAtUnclosed: Boolean): String {
        val scanner = Scanner(raw)
        scanner.run()
        val parsed = scanner.result()
        val ranges = parsed.spoilers
        var cut = if (cutAtUnclosed) scanner.firstUnclosedSpoiler else -1
        if (cut >= 0) {
            val enclosing = ranges.firstOrNull { it.start < cut && cut < it.end }
            if (enclosing != null) cut = enclosing.start
        }
        val builder = StringBuilder(if (cut >= 0) parsed.text.substring(0, cut) else parsed.text)
        ranges
            .filter { cut < 0 || it.end <= cut }
            .sortedByDescending { it.start }
            .forEach { builder.replace(it.start, it.end, spoilerPlaceholder) }
        if (cut >= 0) builder.append(spoilerPlaceholder)
        return builder.toString()
    }

    private const val MARKER_CHARS = "*_~`|"
    private const val TRIPLE_BACKTICK = "```"
    private const val SPOILER_MARKER = "||"

    private val MARKERS = listOf(
        TRIPLE_BACKTICK to MarkupStyle.CODE_BLOCK,
        "`" to MarkupStyle.MONOSPACE,
        "**" to MarkupStyle.BOLD,
        "__" to MarkupStyle.ITALIC,
        "~~" to MarkupStyle.STRIKETHROUGH,
        SPOILER_MARKER to MarkupStyle.SPOILER,
    )

    private class Scanner(private val raw: String) {
        private val out = StringBuilder()
        private val spans = mutableListOf<MarkupSpan>()
        var firstUnclosedSpoiler = -1
            private set

        fun run() {
            scan(0, raw.length)
        }

        fun result(): ParsedMessage = ParsedMessage(out.toString(), spans.toList())

        private fun at(marker: String, index: Int, to: Int): Boolean =
            index + marker.length <= to && raw.startsWith(marker, index)

        private fun scan(from: Int, to: Int) {
            var i = from
            while (i < to) {
                val c = raw[i]
                if (c == '\\') {
                    i = escape(i, to)
                    continue
                }
                val opener = MARKERS.firstOrNull { at(it.first, i, to) }
                if (opener == null) {
                    out.append(c)
                    i++
                    continue
                }
                val marker = opener.first
                val contentStart = i + marker.length
                val close = findClose(marker, contentStart, to)
                if (close < 0) {
                    if (marker == SPOILER_MARKER && firstUnclosedSpoiler < 0) {
                        firstUnclosedSpoiler = out.length
                    }
                    out.append(marker)
                    i = contentStart
                    continue
                }
                if (close == contentStart) {
                    out.append(marker).append(marker)
                    i = close + marker.length
                    continue
                }
                val start = out.length
                val index = spans.size
                if (opener.second == MarkupStyle.CODE_BLOCK || opener.second == MarkupStyle.MONOSPACE) {
                    appendLiteral(contentStart, close)
                } else {
                    scan(contentStart, close)
                }
                spans.add(index, MarkupSpan(opener.second, start, out.length))
                i = close + marker.length
            }
        }

        private fun escape(i: Int, to: Int): Int {
            if (i + 1 < to) {
                val next = raw[i + 1]
                if (next == '\\' || MARKER_CHARS.indexOf(next) >= 0) {
                    out.append(next)
                    return i + 2
                }
            }
            out.append('\\')
            return i + 1
        }

        private fun appendLiteral(from: Int, to: Int) {
            var i = from
            while (i < to) {
                i = if (raw[i] == '\\') escape(i, to) else {
                    out.append(raw[i])
                    i + 1
                }
            }
        }

        private fun findClose(marker: String, from: Int, to: Int): Int {
            val skipCode = !marker.startsWith("`")
            var j = from
            while (j < to) {
                if (raw[j] == '\\') {
                    j += 2
                    continue
                }
                if (skipCode) {
                    if (at(TRIPLE_BACKTICK, j, to)) {
                        val inner = findClose(TRIPLE_BACKTICK, j + 3, to)
                        j = if (inner >= 0) inner + 3 else j + 3
                        continue
                    }
                    if (raw[j] == '`') {
                        val inner = findClose("`", j + 1, to)
                        j = if (inner >= 0) inner + 1 else j + 1
                        continue
                    }
                }
                if (at(marker, j, to)) return j
                j++
            }
            return -1
        }
    }
}
