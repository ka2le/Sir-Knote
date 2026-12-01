package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

internal fun Instrumentation.summaryChecks(context: Context, large: Boolean) = runBlocking {
    suspend fun main(action: () -> Unit) = withContext(Dispatchers.Main) { action() }
    val eleven = "Sir Knote · one two three four five six seven eight nine"
    val fixtures = listOf(
        Note(id = "text", checklist = false, body = "Unique opening words stay in the body. More text fits here now, so there is room to see the idea before opening the note.",
            summary = "Sir Knote · Convert notes into lists", summaryRevision = 0, tags = setOf("App"), updated = 4),
        Note(id = "list", checklist = true, items = listOf(CheckItem(text = "First untouched item"), CheckItem(text = "Another item")),
            summary = "Groceries · Milk and bread", summaryRevision = 0, tags = setOf("Food"), updated = 3),
        Note(id = "title", checklist = false, title = "Own title stays", body = "Keep the original title and preview together", summary = eleven,
            summaryRevision = 0, tags = setOf("Idea"), updated = 2),
        Note(id = "long", checklist = false, body = "A separate note with a longer generated summary", summary = "$eleven ten",
            summaryRevision = 0, tags = setOf("Work"), updated = 1))
    NoteStore(context).use { it.write(fixtures.map { n -> NoteChange(n.id, n) }, emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    val controller = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    val output = File(targetContext.cacheDir, "summary-ui-${if (large) "large" else "normal"}").apply { mkdirs() }
    fun nodes(): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun visit(n: AccessibilityNodeInfo) { all += n; for (i in 0 until n.childCount) n.getChild(i)?.let(::visit) }
        uiAutomation.clearCache(); uiAutomation.rootInActiveWindow?.let(::visit)
        return all
    }
    suspend fun label(text: String): AccessibilityNodeInfo = withTimeout(6000) {
        var n: AccessibilityNodeInfo? = null
        while (n == null) { n = nodes().firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }; if (n == null) delay(80) }
        n
    }
    suspend fun tap(text: String) {
        var n = label(text)
        while (!n.isClickable && n.parent != null) n = n.parent
        val rect = Rect().also(n::getBoundsInScreen); val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(down, down + action * 40L, action,
            rect.exactCenterX(), rect.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(350)
    }
    fun capture(name: String) {
        uiAutomation.takeScreenshot()?.let { bmp -> File(output, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle() }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.3f else 1f)) {
                NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
            }
        } } }
        label("Own title stays"); label(fixtures[0].body)
        check(!controller.ui.value.summariesOnly)
        check(nodes().none { it.text?.toString() == "Unique opening" })
        capture("overview")
        tap("Notes options"); label("Summaries only"); capture("menu")
        tap("Summaries only")
        withTimeout(4000) { controller.ui.first { it.summariesOnly } }
        label(fixtures[0].summary); label(eleven); label("$eleven…")
        check(nodes().none { it.text?.toString() == "Own title stays" || it.text?.toString() == fixtures[0].body })
        check(context.getSharedPreferences("notes_overview", 0).getBoolean("summariesOnly", false))
        capture("summaries")
        tap(fixtures[0].summary); label("Save and return to notes"); capture("editor")
        tap("Save and return to notes"); label(fixtures[0].summary)
        tap("Notes options"); tap("Summaries only"); label("Own title stays")
        check(!controller.ui.value.summariesOnly)
        check(!context.getSharedPreferences("notes_overview", 0).getBoolean("summariesOnly", true))
        capture("restored-overview")
        // Linked writers must persist summaries without advancing content revision or update date.
        val linked = Note(id = BooksWire.NOTE_ID, checklist = true, listKind = BooksWire.KIND, title = "Books", revision = 4, updated = 77)
        val reading = Note(id = "readwing-summary", checklist = true, listKind = BookNotesWire.KIND, title = "Book thoughts", revision = 5, updated = 88)
        NoteStore(context).use { it.write(listOf(linked, reading).map { n -> NoteChange(n.id, n) }, emptyList()) }
        val first = BooksRepository.get(context).edit(linked, linked.copy(summary = "Books · The next book to get", summaryRevision = 4))!!
        val second = ReadingNotesRepository.get(context).edit(reading, reading.copy(summary = "Book thoughts · A remembered passage", summaryRevision = 5))!!
        check(first.revision == 4L && first.updated == 77L && !first.needsSummary)
        check(second.revision == 5L && second.updated == 88L && !second.needsSummary)
        NoteStore(context).use { store ->
            val loaded = store.load().first
            check(loaded.single { it.id == linked.id }.summary == first.summary)
            check(loaded.single { it.id == reading.id }.summary == second.summary)
        }
    } finally { main { controller.close(); activity.finish() }; scope.cancel(); engine.release() }
}
