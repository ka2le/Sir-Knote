package dev.kalle.aichat

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.node.*
import org.commonmark.node.Text as MarkdownText
import org.commonmark.parser.Parser

private val parser = Parser.builder().extensions(listOf(StrikethroughExtension.create())).build()
private val codeStyle = SpanStyle(fontFamily = MonoFace, fontSize = 14.sp, background = Line)
private val linkStyle = TextLinkStyles(style = SpanStyle(color = Mint, textDecoration = TextDecoration.Underline))

private fun Node.children() = generateSequence(firstChild) { it.next }

@Composable
internal fun ThinkingBlock(text: String, streaming: Boolean, inspect: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button,
            onClickLabel = if (expanded) "Hide thinking".ui() else "Show thinking".ui(),
            onClick = { inspect(); expanded = !expanded })
            .semantics { stateDescription = if (expanded) "Expanded".ui() else "Collapsed".ui() }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (streaming) "Thinking…".ui() else "Thoughts".ui(), color = Muted, style = Type.small)
            Canvas(Modifier.size(12.dp)) {
                val path = Path().apply {
                    if (expanded) { moveTo(size.width * .2f, size.height * .35f); lineTo(size.width * .5f, size.height * .65f); lineTo(size.width * .8f, size.height * .35f) }
                    else { moveTo(size.width * .35f, size.height * .2f); lineTo(size.width * .65f, size.height * .5f); lineTo(size.width * .35f, size.height * .8f) }
                }
                drawPath(path, Muted, style = Stroke(1.5.dp.toPx()))
            }
            if (streaming) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.2.dp, color = Mint)
        }
        if (expanded) SelectionContainer {
            ChatMessage(text, Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 12.dp))
        }
    }
}

@Composable
internal fun ChatMessage(source: String, modifier: Modifier = Modifier) {
    val document = remember(source) { parser.parse(source) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in document.children()) MessageBlock(block)
    }
}

@Composable
private fun MessageBlock(block: Node) {
    when (block) {
        is Paragraph, is Heading -> {
            val style = when ((block as? Heading)?.level) {
                null -> Type.item.copy(lineHeight = 25.sp)
                1 -> Type.heading
                2 -> Type.entry
                else -> Type.item.copy(fontWeight = FontWeight.SemiBold)
            }
            Text(remember(block) { buildAnnotatedString { appendChildren(block) } }, color = Ink, style = style)
        }
        is FencedCodeBlock -> CodeBlock(block.literal)
        is IndentedCodeBlock -> CodeBlock(block.literal)
        is HtmlBlock -> Text(block.literal.trimEnd('\n'), color = Ink, style = Type.item)
        is ThematicBreak -> HorizontalDivider(color = Line)
        is BlockQuote -> Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Spacer(Modifier.fillMaxHeight().width(2.dp).background(Mint.copy(alpha = .5f)))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { for (child in block.children()) MessageBlock(child) }
        }
        is ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(if (block.isTight) 2.dp else 8.dp)) {
            val first = (block as? OrderedList)?.markerStartNumber ?: 1
            for ((index, item) in block.children().withIndex()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (block is OrderedList) "${first + index}." else "–", color = Faint,
                        style = if (block is OrderedList) Type.item.copy(fontFamily = MonoFace, fontSize = 14.sp, lineHeight = 25.sp) else Type.item.copy(lineHeight = 25.sp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { for (child in item.children()) MessageBlock(child) }
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(code: String) {
    Box(Modifier.fillMaxWidth().background(Panel, Corner).border(.6.dp, Line, Corner).padding(12.dp)) {
        Text(code.removeSuffix("\n"), Modifier.horizontalScroll(rememberScrollState()), softWrap = false,
            color = Ink, style = Type.meta.copy(fontSize = 13.sp, lineHeight = 19.sp, letterSpacing = 0.sp))
    }
}

private fun AnnotatedString.Builder.appendChildren(parent: Node) {
    for (node in parent.children()) {
        when (node) {
            is MarkdownText -> append(node.literal)
            is Code -> withStyle(codeStyle) { append(node.literal) }
            is HtmlInline -> append(node.literal)
            is SoftLineBreak, is HardLineBreak -> append('\n')
            is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendChildren(node) }
            is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendChildren(node) }
            is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendChildren(node) }
            is Link -> {
                val url = node.destination
                if (url.startsWith("https://", true) || url.startsWith("http://", true)) {
                    withLink(LinkAnnotation.Url(url, linkStyle)) { appendChildren(node) }
                } else appendChildren(node)
            }
            else -> appendChildren(node)
        }
    }
}
