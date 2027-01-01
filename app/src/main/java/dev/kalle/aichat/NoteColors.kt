package dev.kalle.aichat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal data class NoteColor(val name: String, val value: Long)

// Keep the original eight choices first, independent of the configured starter tags.
internal val noteColors = listOf(
    NoteColor("Mint", 0xFF91DBAD),
    NoteColor("Amber", 0xFFFFCA79),
    NoteColor("Lavender", 0xFFC5A8F5),
    NoteColor("Blue", 0xFF8FBFF7),
    NoteColor("Teal", 0xFF7AD6D2),
    NoteColor("Pink", 0xFFF6A5AE),
    NoteColor("Peach", 0xFFECAA7E),
    NoteColor("Olive", 0xFFAFC981),
    NoteColor("Coral", 0xFFF18B82),
    NoteColor("Rose", 0xFFE999BD),
    NoteColor("Orchid", 0xFFD59DE8),
    NoteColor("Periwinkle", 0xFFA5ACF5),
    NoteColor("Sky", 0xFF80D0EF),
    NoteColor("Turquoise", 0xFF60C4B5),
    NoteColor("Sage", 0xFFA7BFAF),
    NoteColor("Lime", 0xFFD0DA83),
    NoteColor("Butter", 0xFFF0DEA0),
    NoteColor("Sand", 0xFFD5BDA1),
    NoteColor("Silver", 0xFFB8BEC8),
    NoteColor("Slate", 0xFF8D9CA9),
)

private val foodColors = listOf(
    NoteColor("Yolk", YOLK), NoteColor("Carrot", CARROT),
    NoteColor("Cucumber", CUCUMBER), NoteColor("Berry", BERRY),
)

@Composable
internal fun ColorChoices(selected: Long?, subject: String, modifier: Modifier = Modifier,
                          allowNone: Boolean = false, food: Boolean = false, change: (Long?) -> Unit) {
    val palette = if (food) foodColors + noteColors else noteColors
    val choices = if (allowNone) listOf<NoteColor?>(null) + palette else palette
    FlowRow(modifier.fillMaxWidth().selectableGroup()) {
        choices.forEach { choice ->
            val active = selected == choice?.value
            Box(Modifier.size(48.dp).semantics {
                contentDescription = if (choice == null) ui("No @1 color", subject.lowercase()) else ui("@1 color @2", subject, choice.name.ui())
            }.selectable(active, role = Role.RadioButton) { change(choice?.value) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(30.dp).border(if (active) 1.5.dp else .6.dp, if (active) Ink else Line, Corner),
                    contentAlignment = Alignment.Center) {
                    if (choice == null) Glyph(R.drawable.ic_close, Modifier.size(16.dp), Faint)
                    else Box(Modifier.size(20.dp).background(Color(choice.value), Corner))
                }
            }
        }
    }
}
