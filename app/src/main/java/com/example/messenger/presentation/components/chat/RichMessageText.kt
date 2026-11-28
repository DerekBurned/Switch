package com.example.messenger.presentation.components.chat

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.messenger.R
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.richtext.MarkupStyle
import com.example.messenger.domain.richtext.MessageMarkup
import com.example.messenger.domain.richtext.ParsedMessage
import com.example.messenger.presentation.featureflag.featureEnabled
import com.example.messenger.presentation.theme.MessengerTheme
import kotlinx.coroutines.withTimeoutOrNull

private const val SPOILER_FADE_MS = 180
private const val SPOILER_BLUR_RADIUS = 12f
private const val SPOILER_PATCH_CORNER_DP = 3

@Composable
fun RichMessageText(
    raw: String,
    messageKey: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
) {
    if (!featureEnabled(FeatureFlag.MESSAGE_RICH_TEXT)) {
        Text(text = raw, color = color, fontSize = fontSize, modifier = modifier)
        return
    }
    val parsed = remember(raw) { MessageMarkup.parse(raw) }
    val annotated = remember(parsed, color) { buildAnnotated(parsed, color) }
    val spoilers = remember(parsed) { parsed.spoilers }
    if (spoilers.isEmpty()) {
        Text(text = annotated, color = color, fontSize = fontSize, modifier = modifier)
        return
    }

    var revealed by remember(messageKey) { mutableStateOf(emptySet<Int>()) }
    val layoutState = remember(parsed) { mutableStateOf<TextLayoutResult?>(null) }
    val covers: List<State<Float>> = spoilers.map { spoiler ->
        animateFloatAsState(
            targetValue = if (spoiler.start in revealed) 0f else 1f,
            animationSpec = tween(SPOILER_FADE_MS),
            label = "spoilerCover",
        )
    }
    val hiddenLabel = stringResource(R.string.chat_spoiler_hidden)
    val description = remember(parsed, revealed, hiddenLabel) {
        val builder = StringBuilder(parsed.text)
        spoilers
            .filter { it.start !in revealed }
            .sortedByDescending { it.start }
            .forEach { builder.replace(it.start, it.end, hiddenLabel) }
        builder.toString()
    }

    fun settledLayout(): TextLayoutResult? =
        layoutState.value?.takeIf { it.layoutInput.text.text == parsed.text }

    fun hiddenPaths(result: TextLayoutResult): List<Pair<Path, Float>> =
        spoilers.mapIndexedNotNull { index, spoiler ->
            val alpha = covers[index].value
            if (alpha > 0f) result.getPathForRange(spoiler.start, spoiler.end) to alpha else null
        }

    Box(
        modifier = modifier
            .pointerInput(parsed) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation()
                    }
                    if (up == null) return@awaitEachGesture
                    val result = settledLayout() ?: return@awaitEachGesture
                    val offset = result.getOffsetForPosition(down.position)
                    val hit = spoilers.firstOrNull { offset in it.start until it.end }
                    if (hit != null) revealed = revealed + hit.start
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                onClick {
                    revealed = revealed + spoilers.map { it.start }
                    true
                }
            },
    ) {
        Text(
            text = annotated,
            color = color,
            fontSize = fontSize,
            onTextLayout = { layoutState.value = it },
            modifier = Modifier
                .drawWithContent {
                    val result = settledLayout() ?: return@drawWithContent
                    drawWithout(hiddenPaths(result).map { it.first }, 0)
                }
                .clearAndSetSemantics {},
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Text(
                text = annotated,
                color = color,
                fontSize = fontSize,
                modifier = Modifier
                    .drawWithContent {
                        val result = settledLayout() ?: return@drawWithContent
                        drawClippedTo(hiddenPaths(result))
                    }
                    .graphicsLayer {
                        renderEffect = BlurEffect(
                            SPOILER_BLUR_RADIUS,
                            SPOILER_BLUR_RADIUS,
                            TileMode.Decal,
                        )
                    }
                    .clearAndSetSemantics {},
            )
        } else {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        val result = settledLayout() ?: return@drawBehind
                        val cornerPx = SPOILER_PATCH_CORNER_DP.dp.toPx()
                        hiddenPaths(result).forEach { (path, alpha) ->
                            drawPath(path = path, color = color, alpha = alpha)
                            drawPath(
                                path = path,
                                color = color,
                                alpha = alpha,
                                style = Stroke(width = cornerPx * 2f, join = StrokeJoin.Round),
                            )
                        }
                    },
            )
        }
    }
}

private fun ContentDrawScope.drawWithout(paths: List<Path>, index: Int) {
    if (index >= paths.size) {
        drawContent()
    } else {
        clipPath(paths[index], ClipOp.Difference) {
            this@drawWithout.drawWithout(paths, index + 1)
        }
    }
}

private fun ContentDrawScope.drawClippedTo(hidden: List<Pair<Path, Float>>) {
    hidden.forEach { (path, alpha) ->
        val paint = Paint().apply { this.alpha = alpha }
        drawIntoCanvas { canvas ->
            canvas.saveLayer(size.toRect(), paint)
            clipPath(path) {
                this@drawClippedTo.drawContent()
            }
            canvas.restore()
        }
    }
}

private fun buildAnnotated(parsed: ParsedMessage, color: Color): AnnotatedString =
    AnnotatedString.Builder(parsed.text).apply {
        parsed.spans.forEach { span ->
            val style = when (span.style) {
                MarkupStyle.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                MarkupStyle.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                MarkupStyle.STRIKETHROUGH -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                MarkupStyle.MONOSPACE -> SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = color.copy(alpha = 0.10f),
                )
                MarkupStyle.CODE_BLOCK -> SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = color.copy(alpha = 0.18f),
                )
                MarkupStyle.SPOILER -> null
            }
            if (style != null) addStyle(style, span.start, span.end)
        }
    }.toAnnotatedString()

@Preview
@Composable
private fun RichMessageTextAllMarkersPreview() {
    MessengerTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            RichMessageText(
                raw = "**bold** __italic__ ~~strike~~ `mono` ||secret|| ```block```",
                messageKey = "all",
                color = Color.Black,
                fontSize = 15.sp,
            )
        }
    }
}

@Preview
@Composable
private fun RichMessageTextBoldInSpoilerPreview() {
    MessengerTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            RichMessageText(
                raw = "Before ||hidden **bold** part|| after, wrapping over a couple of lines of text",
                messageKey = "nested",
                color = Color.Black,
                fontSize = 15.sp,
            )
        }
    }
}

@Preview
@Composable
private fun RichMessageTextCodeBlockPreview() {
    MessengerTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            RichMessageText(
                raw = "Run this:\n```val x = 1\nprintln(x)```\nthen done",
                messageKey = "code",
                color = Color.Black,
                fontSize = 15.sp,
            )
        }
    }
}

@Preview
@Composable
private fun RichMessageTextOnlySpoilerPreview() {
    MessengerTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            RichMessageText(
                raw = "||123456||",
                messageKey = "only",
                color = Color.Black,
                fontSize = 15.sp,
            )
        }
    }
}
