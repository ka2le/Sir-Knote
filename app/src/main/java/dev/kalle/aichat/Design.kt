package dev.kalle.aichat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Neutral charcoal surfaces; the launcher's green survives only in small sage accents.
internal val Night = Color(0xFF121315)
internal val Panel = Color(0xFF1B1C1F)
internal val Raised = Color(0xFF27292D)
internal val Line = Color(0xFF383A40)
internal val Rule = Color(0xFF24262A)
internal val Ink = Color(0xFFECECEF)
internal val Muted = Color(0xFFA6A8AD)
internal val Faint = Color(0xFF8E9096)
internal val Mint = Color(0xFFA7BFAF)
internal val Danger = Color(0xFFFFB6AC)

internal val SansFace = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold),
)
internal val MonoFace = FontFamily(
    Font(R.font.plex_mono_regular, FontWeight.Normal),
    Font(R.font.plex_mono_medium, FontWeight.Medium),
)

// Sans for everything you read and write; mono for what the system tells you (dates, counts, box numbers).
internal object Type {
    val display = TextStyle(fontFamily = SansFace, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-.3).sp)
    val title = TextStyle(fontFamily = SansFace, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp, letterSpacing = (-.2).sp)
    val heading = TextStyle(fontFamily = SansFace, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = (-.1).sp)
    val entry = TextStyle(fontFamily = SansFace, fontWeight = FontWeight.Medium, fontSize = 16.5.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = SansFace, fontSize = 16.5.sp, lineHeight = 27.sp)
    val item = TextStyle(fontFamily = SansFace, fontSize = 16.5.sp, lineHeight = 23.sp)
    val small = TextStyle(fontFamily = SansFace, fontSize = 14.5.sp, lineHeight = 20.sp)
    val tiny = TextStyle(fontFamily = SansFace, fontSize = 12.sp, lineHeight = 16.sp)
    val meta = TextStyle(fontFamily = MonoFace, fontSize = 10.5.sp, lineHeight = 15.sp, letterSpacing = .8.sp)
    val caps = TextStyle(fontFamily = MonoFace, fontSize = 10.5.sp, lineHeight = 15.sp, letterSpacing = 1.3.sp)
    val number = TextStyle(fontFamily = MonoFace, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp)
}

private val typography = Typography().let { base ->
    fun TextStyle.sans() = copy(fontFamily = SansFace)
    base.copy(
        displayLarge = base.displayLarge.sans(), displayMedium = base.displayMedium.sans(), displaySmall = base.displaySmall.sans(),
        headlineLarge = base.headlineLarge.sans(), headlineMedium = base.headlineMedium.sans(),
        // Dialog titles; matches Type.heading (not referenced directly to keep static initialisation acyclic).
        headlineSmall = TextStyle(fontFamily = SansFace, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = (-.1).sp),
        titleLarge = base.titleLarge.sans(), titleMedium = base.titleMedium.sans(), titleSmall = base.titleSmall.sans(),
        bodyLarge = base.bodyLarge.sans(), bodyMedium = base.bodyMedium.sans(), bodySmall = base.bodySmall.sans(),
        labelLarge = base.labelLarge.sans(), labelMedium = base.labelMedium.sans(), labelSmall = base.labelSmall.sans(),
    )
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp), small = RoundedCornerShape(3.dp), medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(6.dp), extraLarge = RoundedCornerShape(8.dp),
)

private val scheme = darkColorScheme(
    primary = Ink, onPrimary = Night, primaryContainer = Raised, onPrimaryContainer = Ink,
    secondary = Mint, onSecondary = Night, secondaryContainer = Raised, onSecondaryContainer = Ink,
    tertiary = Muted, onTertiary = Night, tertiaryContainer = Raised, onTertiaryContainer = Ink,
    background = Night, onBackground = Ink,
    surface = Panel, onSurface = Ink, surfaceVariant = Raised, onSurfaceVariant = Muted,
    surfaceDim = Night, surfaceBright = Raised, surfaceTint = Color.Transparent,
    surfaceContainerLowest = Night, surfaceContainerLow = Panel, surfaceContainer = Panel,
    surfaceContainerHigh = Raised, surfaceContainerHighest = Line,
    inverseSurface = Ink, inverseOnSurface = Night, inversePrimary = Night,
    outline = Line, outlineVariant = Rule, error = Danger, onError = Night,
)

@Composable
internal fun SirKnoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
}

internal val Corner = RoundedCornerShape(4.dp)

// Notes geometry. Text starts and ends on the margin. Every trailing control is a 48 dp box held NotesEdge from
// the side, which puts all of their glyphs on one line from the header down to the last row.
internal val NotesMargin = 20.dp
internal val NotesEdge = 4.dp
internal val NotesIcon = 22.dp

// Whatever has a colour in Notes is bound along its leading edge, like a page into its cover.
internal fun Modifier.bound(color: Color?, wash: Float = 0f): Modifier = if (color == null) this else drawBehind {
    if (wash > 0f) drawRect(color.copy(alpha = wash))
    drawRect(color, size = Size(3.dp.toPx(), size.height))
}

@Composable
internal fun Glyph(icon: Int, modifier: Modifier = Modifier.size(20.dp), color: Color = Muted) {
    Icon(painterResource(icon), contentDescription = null, modifier = modifier, tint = color)
}

// Bare icons by default; the filled variant gives the primary action a neutral, high-contrast key.
@Composable
internal fun Tool(icon: Int, label: String, enabled: Boolean = true, filled: Boolean = false,
                  tint: Color = Muted, iconSize: Dp = 20.dp, onLongClickLabel: String? = null,
                  onLongClick: (() -> Unit)? = null, action: () -> Unit) {
    val click = if (onLongClick == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action)
        else Modifier.combinedClickable(enabled = enabled, role = Role.Button, onClick = action,
            onLongClickLabel = onLongClickLabel, onLongClick = onLongClick)
    Box(Modifier.size(48.dp).clip(Corner).then(click)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (filled) Box(Modifier.size(40.dp).background(if (enabled) Ink else Line, Corner), contentAlignment = Alignment.Center) {
            Glyph(icon, Modifier.size(iconSize), color = if (enabled) Night else Muted)
        } else Glyph(icon, Modifier.size(iconSize), color = if (enabled) tint else tint.copy(alpha = .35f))
    }
}

@Composable
internal fun Hairline(modifier: Modifier = Modifier, color: Color = Line) {
    HorizontalDivider(modifier, thickness = .6.dp, color = color)
}

@Composable
internal fun Caps(text: String, modifier: Modifier = Modifier, color: Color = Faint, maxLines: Int = 1) {
    Text(text.uppercase(), modifier, color = color, style = Type.caps, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

// A square ledger tick instead of Material's rounded checkbox. A settled tick has been filed
// with the finished rows: the mark stays sage, but its block no longer outweighs open work.
@Composable
internal fun Tick(checked: Boolean, label: String, onToggle: (() -> Unit)?, modifier: Modifier = Modifier, settled: Boolean = false) {
    val interactive = if (onToggle != null) Modifier.toggleable(checked, role = Role.Checkbox) { onToggle() } else Modifier
    Box(modifier.size(48.dp).then(interactive).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(18.dp)) {
            val radius = CornerRadius(3.dp.toPx())
            if (checked) {
                drawRoundRect(if (settled) Mint.copy(alpha = .16f) else Mint, cornerRadius = radius)
                val mark = Path().apply {
                    moveTo(size.width * .25f, size.height * .53f)
                    lineTo(size.width * .43f, size.height * .70f)
                    lineTo(size.width * .76f, size.height * .33f)
                }
                drawPath(mark, if (settled) Mint else Night, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            } else {
                val width = 1.4.dp.toPx()
                drawRoundRect(Muted, topLeft = Offset(width / 2, width / 2), size = Size(size.width - width, size.height - width),
                    cornerRadius = radius, style = Stroke(width))
            }
        }
    }
}

// An underlined field without a box, for search and quick entry.
@Composable
internal fun PlainField(value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
                        icon: Int? = R.drawable.ic_search, done: (() -> Unit)? = null, underline: Boolean = true,
                        trailing: (@Composable () -> Unit)? = null) {
    val style = Type.small.copy(fontSize = 15.sp, color = Ink)
    Row(modifier.heightIn(min = 48.dp).drawBehind {
        if (underline) drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx())
    }, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Glyph(icon, Modifier.size(16.dp), Faint)
            Spacer(Modifier.width(10.dp))
        }
        BasicTextField(value, change, Modifier.weight(1f).semantics { contentDescription = hint }, singleLine = true,
            textStyle = style, cursorBrush = SolidColor(Mint),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (done != null) ImeAction.Done else ImeAction.Search),
            keyboardActions = KeyboardActions(onDone = { done?.invoke() }),
            decorationBox = { inner -> Box {
                if (value.isEmpty()) Text(hint, style = style.copy(color = Faint), maxLines = 1)
                inner()
            } })
        if (value.isNotEmpty() && done == null) Tool(R.drawable.ic_close, "Clear".ui(), tint = Faint) { change("") }
        trailing?.invoke()
    }
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, action: () -> Unit) {
    Box(modifier.heightIn(min = 44.dp).clip(Corner).background(if (enabled) Ink else Line)
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) Night else Muted, style = Type.small.copy(fontWeight = FontWeight.SemiBold))
    }
}

@Composable
internal fun CreationKeys(enabled: Boolean, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.alpha(if (enabled) 1f else .4f).shadow(6.dp, Corner).clip(Corner).background(Raised)
        .border(.6.dp, Line, Corner),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
internal fun CreationKey(icon: Int, label: String, enabled: Boolean, size: Dp = 48.dp, action: () -> Unit) {
    Box(Modifier.size(size).clickable(enabled = enabled, role = Role.Button, onClick = action)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Glyph(icon, Modifier.size(22.dp), Mint)
    }
}

@Composable
internal fun QuietButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Ink,
                         action: () -> Unit) {
    Box(modifier.heightIn(min = 44.dp).clip(Corner).clickable(enabled = enabled, role = Role.Button, onClick = action)
        .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (enabled) color else Faint, style = Type.small.copy(fontWeight = FontWeight.Medium))
    }
}

// One-line status strip with a mint (or red) margin rule, used for Undo and errors.
@Composable
internal fun Notice(text: String, color: Color = Mint, action: String? = null, onAction: (() -> Unit)? = null,
                    dismiss: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().background(Panel).drawBehind { drawRect(color, size = Size(2.dp.toPx(), size.height)) }
        .heightIn(min = 48.dp).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text.messageText(), Modifier.weight(1f).padding(vertical = 8.dp), color = if (color == Danger) Danger else Ink,
            style = Type.small.copy(fontSize = 13.5.sp))
        if (action != null && onAction != null) Text(action.ui().uppercase(), Modifier.clip(Corner).clickable(role = Role.Button, onClick = onAction)
            .padding(horizontal = 12.dp, vertical = 14.dp), color = Mint, style = Type.caps.copy(fontWeight = FontWeight.Medium))
        if (dismiss != null) Tool(R.drawable.ic_close, "Dismiss".ui(), tint = Faint, action = dismiss) else Spacer(Modifier.width(8.dp))
    }
}

@Composable
internal fun SheetTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, style = Type.heading, color = Ink)
}

@Composable
internal fun Menu(expanded: Boolean, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded, dismiss, shape = Corner, containerColor = Panel, tonalElevation = 0.dp,
        shadowElevation = 14.dp, border = BorderStroke(.6.dp, Line), content = content)
}

@Composable
internal fun MenuAction(label: String, enabled: Boolean = true, color: Color = Ink, action: () -> Unit) {
    DropdownMenuItem(text = { Text(label, style = Type.small.copy(fontSize = 15.sp), color = if (enabled) color else Faint) },
        onClick = action, enabled = enabled, modifier = Modifier.heightIn(min = 46.dp),
        contentPadding = PaddingValues(horizontal = 18.dp))
}

@Composable
internal fun MenuDivider() {
    Hairline(Modifier.padding(vertical = 4.dp))
}

// Filter tab: a coloured square and a name, underlined when selected. No pills.
@Composable
internal fun TagTab(name: String, color: Color?, selected: Boolean, label: String = name, action: () -> Unit) {
    val accent = color ?: Mint
    Row(Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }.selectable(selected, role = Role.Tab, onClick = action).drawBehind {
        if (selected) drawRect(accent, Offset(0f, size.height - 1.5.dp.toPx()), Size(size.width, 1.5.dp.toPx()))
    }.padding(horizontal = 4.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (color != null) Box(Modifier.size(6.dp).background(color, RoundedCornerShape(1.dp)))
        Text(name, color = if (selected) Ink else Muted, style = Type.small.copy(fontSize = 13.5.sp), maxLines = 1)
    }
}

// Selectable token for the tag picker.
@Composable
internal fun TagToken(name: String, color: Color, selected: Boolean, label: String = name, action: () -> Unit) {
    val shape = RoundedCornerShape(3.dp)
    Row(Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }.clip(shape).background(if (selected) color.copy(alpha = .13f) else Color.Transparent)
        .border(.6.dp, if (selected) color.copy(alpha = .6f) else Line, shape)
        .toggleable(selected, role = Role.Checkbox) { action() }.padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(6.dp).background(color, RoundedCornerShape(1.dp)))
        Text(name, color = if (selected) Ink else Muted, style = Type.small.copy(fontSize = 13.5.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// Read-only tag for metadata lines.
@Composable
internal fun TagInline(name: String, color: Color, style: TextStyle = Type.tiny) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(5.dp).background(color, RoundedCornerShape(1.dp)))
        Text(name, color = Muted, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun switchColors() = SwitchDefaults.colors(checkedThumbColor = Night, checkedTrackColor = Mint,
    checkedBorderColor = Mint, uncheckedThumbColor = Muted, uncheckedTrackColor = Night, uncheckedBorderColor = Line)

internal fun shortDate(ms: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val pattern = when {
        sameYear && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) -> "HH:mm"
        sameYear -> "d MMM"
        else -> "d MMM yyyy"
    }
    return SimpleDateFormat(pattern, AppLanguage.locale).format(Date(ms))
}
