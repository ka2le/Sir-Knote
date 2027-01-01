package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Real UI gestures against isolated local data; never sends model requests. */
internal fun Instrumentation.workspaceChecks(context: Context, undoOnly: Boolean = false) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(7000) { while (!check()) delay(100) }
    val chatId = ChatStore(context).use { store ->
        val (chat, turn) = store.begin(null, "Workspace fixture chat", "Fixture")
        store.finish(turn, (1..28).joinToString("\n\n") {
            "**Paragraph $it.** White light contains many wavelengths. Their relative intensity determines how strongly each color appears."
        }, "complete", "Fixture", null)
        chat
    }
    context.getSharedPreferences("chat", 0).edit().putLong("chat", chatId).putString("workspaceTab", "NOTES").commit()
    val fixtures = listOf(
        Note(checklist = false, title = "First fixture", body = "A note preview with enough text to wrap across lines.", updated = 30,
            tags = setOf("Work", "App")),
        Note(checklist = true, title = "Second fixture", items = listOf(CheckItem(text = "One item")), updated = 20),
        Note(checklist = false, title = "Third fixture", body = "Another note", updated = 10))
    NoteStore(context).use { it.write(fixtures.map { note -> NoteChange(note.id, note) }, emptyList()) }
    val models = ViewModelStore()
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    lateinit var vm: ChatViewModel
    main { vm = ChatViewModel(app); models.put("fixture", vm) }
    vm.notes.ui.first { it.ready }
    await { vm.ui.value.current == chatId && !vm.ui.value.busy }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "notes overview"
    fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (index in 0 until node.childCount) node.getChild(index)?.let { find(it, predicate)?.let { found -> return found } }
        return null
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(7000) {
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        var found = uiAutomation.rootInActiveWindow?.let { find(it, predicate) }
        while (found == null) {
            delay(100)
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            found = uiAutomation.rootInActiveWindow?.let { find(it, predicate) }
        }
        found
    }
    suspend fun label(text: String) = node { it.contentDescription?.toString()?.equals(text, true) == true || it.text?.toString()?.equals(text, true) == true }
    fun checkNoRedo() {
        waitForIdleSync()
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        check(uiAutomation.rootInActiveWindow?.let { root -> find(root) { it.contentDescription?.toString()?.substringBefore(" · ") == "Redo" } } == null) {
            "Redo must be hidden when there is no action to redo"
        }
    }
    suspend fun checkNoOverviewHistory() {
        await {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            uiAutomation.rootInActiveWindow?.let { root ->
                find(root) { it.contentDescription?.toString()?.substringBefore(" · ") in setOf("Undo", "Redo") } == null
            } == true
        }
    }
    fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    fun tap(node: AccessibilityNodeInfo) {
        val b = bounds(node)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, now + action * 50L, action, b.exactCenterX(), b.exactCenterY(), 0).also {
                sendPointerSync(it); it.recycle()
            }
        }
    }
    suspend fun tap(text: String) { waitForIdleSync(); delay(250); tap(label(text)); delay(350) }
    suspend fun field(text: String): AccessibilityNodeInfo {
        var candidate = label(text)
        while (!candidate.isEditable) candidate = candidate.parent ?: error("No editable parent for $text")
        return candidate
    }
    suspend fun set(text: String, value: String) {
        tap(label(text)); delay(200)
        withTimeout(3000) {
            while (!field(text).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            })) delay(100)
        }
        delay(150)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "workspace-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    try {
        main { activity.setContent { SirKnoteTheme { Workspace(vm, 0) } } }
        val first = bounds(label("First fixture")); val second = bounds(label("Second fixture"))
        checkNoOverviewHistory()
        check(first.top == second.top && first.left < second.left) { "Notes are not in two columns: $first, $second" }
        val newNote = bounds(label("New note")); val newList = bounds(label("New list"))
        check(newNote.top == newList.top && newNote.bottom == newList.bottom && newNote.right <= newList.left) {
            "Note and list creation keys must sit side by side without overlap: $newNote, $newList"
        }
        capture("notes")
        stage = "floating Undo for manual list changes"
        tap("Second fixture")
        check(!label("Undo").isEnabled)
        checkNoRedo()
        tap("Check One item")
        await { vm.notes.ui.value.openNote!!.items.single().checked }
        check(label("Undo").isEnabled)
        capture("manual-undo")
        tap("Undo")
        await { !vm.notes.ui.value.openNote!!.items.single().checked }
        check(!label("Undo").isEnabled)
        label("Redo")
        capture("manual-redo")
        tap("Redo")
        await { vm.notes.ui.value.openNote!!.items.single().checked }
        check(label("Undo").isEnabled)
        checkNoRedo()
        tap("Undo")
        await { !vm.notes.ui.value.openNote!!.items.single().checked }
        tap("Add checklist item")
        await { vm.notes.ui.value.openNote!!.items.size == 2 }
        checkNoRedo()
        tap("Undo")
        await { vm.notes.ui.value.openNote!!.items.size == 1 }
        check(!label("Undo").isEnabled)
        tap("Redo")
        await { vm.notes.ui.value.openNote!!.items.size == 2 }
        checkNoRedo()
        tap("Undo")
        await { vm.notes.ui.value.openNote!!.items.size == 1 }
        tap("Save and return to notes")
        checkNoOverviewHistory()
        if (undoOnly) {
            stage = "text redo with keyboard and a new edit"
            tap("First fixture")
            checkNoRedo() // Opening another note clears the old opportunity.
            set("Write…", "A replacement paragraph")
            tap("Undo")
            await { vm.notes.ui.value.openNote!!.body == fixtures[0].body }
            capture("text-redo-keyboard")
            tap("Redo")
            await { vm.notes.ui.value.openNote!!.body == "A replacement paragraph" }
            checkNoRedo()
            tap("Undo")
            set("Write…", "A different paragraph")
            checkNoRedo()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            tap("Save and return to notes")
            checkNoOverviewHistory()
            stage = "overview Undo and Redo for pinning and unpinning"
            repeat(2) { index ->
                var entry = label("First fixture")
                while (!entry.isLongClickable) entry = entry.parent ?: error("No pinnable note entry")
                check(entry.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                tap(if (index == 0) "Pin" else "Unpin")
                await { vm.notes.ui.value.notes.first { it.id == fixtures[0].id }.pinned == (index == 0) }
                val action = if (index == 0) "Pin" else "Unpin"
                label("Undo · $action · First fixture")
                checkNoRedo()
                capture(if (index == 0) "overview-pin-undo" else "overview-unpin-undo")
                tap("Undo · $action · First fixture")
                await { vm.notes.ui.value.notes.first { it.id == fixtures[0].id }.pinned == (index != 0) }
                label("Redo · $action · First fixture")
                capture("overview-redo")
                tap("Redo · $action · First fixture")
                await { vm.notes.ui.value.notes.first { it.id == fixtures[0].id }.pinned == (index == 0) }
                checkNoRedo()
            }
            stage = "deletion Undo is reachable on its destination overview"
            tap("Third fixture"); tap("Note options"); tap("Delete")
            label("Undo · Delete · Third fixture"); capture("overview-delete-undo")
            tap("Undo · Delete · Third fixture")
            await { vm.notes.ui.value.notes.any { it.id == fixtures[2].id } }
            tap("Redo · Delete · Third fixture")
            await { vm.notes.ui.value.notes.none { it.id == fixtures[2].id } }
            tap("Undo · Delete · Third fixture")
            main { vm.notes.renameShown(mapOf(fixtures[1].id to "Renamed list", fixtures[2].id to "Renamed note")) }
            checkNoOverviewHistory()
            main { vm.notes.undo(); vm.notes.redo() }
            await { vm.notes.ui.value.notes.any { it.id == fixtures[1].id && it.title == "Renamed list" } &&
                vm.notes.ui.value.notes.any { it.id == fixtures[2].id && it.title == "Renamed note" } }
            checkNoRedo()
            await {
                NoteStore(context).use { store ->
                    val saved = store.load().first
                    saved.any { it.id == fixtures[0].id && it.body == "A different paragraph" } &&
                        saved.any { it.id == fixtures[1].id && it.title == "Renamed list" } &&
                        saved.any { it.id == fixtures[2].id && it.title == "Renamed note" }
                }
            }
            return@runBlocking
        }
        stage = "title shortcuts"
        tap("Notes"); await { vm.tab.value == WorkspaceTab.CHAT }
        main { vm.writeDraft("Keep this unsent draft") }
        tap("Workspace fixture chat"); await { vm.tab.value == WorkspaceTab.NOTES }
        stage = "settings tabs"
        tap("Settings"); tap("Playground"); await { vm.tab.value == WorkspaceTab.PLAYGROUND }
        tap("Settings"); tap("Notes"); await { vm.tab.value == WorkspaceTab.NOTES }
        tap("Settings"); capture("settings"); tap("Chat"); await { vm.tab.value == WorkspaceTab.CHAT }
        stage = "history additional new chat button"
        tap("Chat history"); capture("history"); tap("New chat")
        await { vm.ui.value.current == null && !vm.ui.value.busy }
        check(vm.ui.value.chats.any { it.id == chatId })
        label("New chat") // Composer shortcut remains.
        capture("new-chat")
        tap("Chat history"); tap("Workspace fixture chat")
        await { vm.ui.value.current == chatId && vm.ui.value.draft == "Keep this unsent draft" }
        node { it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD } }
            .performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        delay(300); capture("chat-overlay")
        tap("Message"); delay(500); capture("chat-overlay-keyboard")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        stage = "prompt overview"
        tap("Settings"); tap("System prompts")
        val shared = bounds(label(PromptTemplate.SHARED.title)); val chat = bounds(label(PromptTemplate.CHAT.title))
        check(shared.top == chat.top && shared.left < chat.left) { "Prompt overview is not in two columns" }
        capture("prompts")
        tap(PromptTemplate.CHAT.title)
        stage = "prompt note editing and tags"
        val custom = PromptTemplate.CHAT.system + "\nPrefer concrete examples."
        stage = "editing prompt title"
        set("Title", "Replies fixture")
        stage = "editing prompt body"
        set("Write…", custom)
        await { vm.prompts.value.getValue(PromptTemplate.CHAT) == custom }
        stage = "opening prompt tags"
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        delay(350)
        repeat(3) {
            uiAutomation.rootInActiveWindow?.let { root ->
                find(root) { it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD } }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }
            delay(300)
        }
        tap(node { it.actionList.any { action -> action.label?.toString() == "Edit tags" } })
        delay(350)
        stage = "toggling prompt tags"
        tap("Work"); tap("App")
        await { vm.promptNotes.value.getValue(PromptTemplate.CHAT).tags == setOf("Work", "App") }
        label("System prompt")
        capture("prompt-tags")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        label("Save and return to system prompts")
        delay(400)
        capture("prompt-editor")
        val stored = PromptSettings(context).note(PromptTemplate.CHAT)
        check(stored.title == "Replies fixture" && stored.body == custom && stored.tags == setOf("Work", "App"))
        check(stored.noteType == NoteType.SYSTEM_PROMPT)
        stage = "assembled and last request views"
        tap("System prompt views"); tap("Assembled")
        label("Assembled · back to edit")
        tap("System prompt views"); tap("Last request")
        label("No request sent for this operation in this session.")
        tap("Last request · back to edit")
        stage = "overview reset and Undo"
        tap("Save and return to system prompts")
        tap("Reset Replies fixture")
        stage = "awaiting overview reset"
        await { vm.prompts.value.getValue(PromptTemplate.CHAT) == PromptTemplate.CHAT.system }
        check(vm.promptNotes.value.getValue(PromptTemplate.CHAT).tags == stored.tags)
        stage = "undoing overview reset"
        tap("Undo")
        await { vm.promptNotes.value.getValue(PromptTemplate.CHAT).body == custom }
        stage = "incomplete draft, editor reset, Undo and reopen"
        tap("Replies fixture")
        val invalid = "My unfinished prompt without shared slot"
        set("Write…", invalid)
        check(vm.prompts.value.getValue(PromptTemplate.CHAT) == custom)
        check(PromptSettings(context).note(PromptTemplate.CHAT).body == invalid)
        tap("Reset Replies fixture")
        await { vm.prompts.value.getValue(PromptTemplate.CHAT) == PromptTemplate.CHAT.system }
        tap("Undo")
        await { vm.promptNotes.value.getValue(PromptTemplate.CHAT).body == invalid }
        check(vm.prompts.value.getValue(PromptTemplate.CHAT) == custom)
        tap("Save and return to system prompts"); tap("Replies fixture")
        check(field("Write…").text.toString() == invalid)
        stage = "reset all and Undo"
        tap("Save and return to system prompts")
        tap("System prompt options"); tap("Reset all prompts to defaults")
        await { vm.promptNotes.value.values.none { it.promptChanged() } }
        tap("Undo")
        await { vm.promptNotes.value.getValue(PromptTemplate.CHAT).body == invalid }
        check(PromptSettings(context).get(PromptTemplate.CHAT) == custom)
        check(PromptSettings(context).note(PromptTemplate.CHAT).tags == stored.tags)
        // Repaired text immediately becomes the active template again.
        main { vm.savePromptNote(vm.promptNotes.value.getValue(PromptTemplate.CHAT).copy(body = custom + "\nRepaired")) }
        check(PromptSettings(context).get(PromptTemplate.CHAT).endsWith("Repaired"))
        check(PromptSettings(context).note(PromptTemplate.CHAT).body.endsWith("Repaired"))
        stage = "tag library and note-style editing"
        tap("Return from system prompts")
        tap("Notes")
        tap("Work") // Keep a filter active through the rename.
        tap("Settings"); tap("Tags")
        val critters = bounds(label("Projects")); val idea = bounds(label("Idea"))
        check(critters.top == idea.top && critters.left < idea.left) { "Tags are not in two columns" }
        capture("tags")
        tap("Work")
        set("Title", "Projects")
        set("Shorthand", "Proj")
        set("Description", "Work and personal projects, planning and delivery.")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        delay(300)
        capture("tag-editor")
        tap("Save and return to tags")
        check(vm.notes.ui.value.notes.first { it.id == fixtures[0].id }.tags == setOf("Projects", "App"))
        check(vm.promptNotes.value.getValue(PromptTemplate.CHAT).tags == setOf("Projects", "App"))
        check(PromptSettings(context).note(PromptTemplate.CHAT).tags == setOf("Projects", "App"))
        check(vm.notes.ui.value.catalog.none { it.name == "Work" })
        check(vm.notes.ui.value.systemPrompt.contains("Work and personal projects"))
        check(!tagCatalog(vm.notes.ui.value.catalog).contains("Proj\"")) // AI receives the full name.
        tap("Return from tags"); label("Reply statistics"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        label("First fixture")
        check(uiAutomation.rootInActiveWindow?.let { find(it) { n -> n.text?.toString() == "Second fixture" } } == null) {
            "Renaming lost the selected filter"
        }
        stage = "two filter rows beside search"
        val search = bounds(label("Search"))
        val allFilter = bounds(label("All")); val crdFilter = bounds(label("Projects"))
        check(allFilter.left > search.left && crdFilter.top > allFilter.top && allFilter.left == crdFilter.left)
        capture("short-filters")
        tap("All")
        stage = "create tag, immediate saves and invalid draft persistence"
        tap("Settings"); tap("Tags"); tap("New tag")
        set("Title", "A long custom tag for weekend adventures")
        set("Shorthand", "Trip")
        set("Description", "Weekend trips, walking trails and places to explore.")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tap("Tag color 3")
        tap("Save and return to tags")
        set("Search", "Weekend trips")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tap("A long custom tag for weekend adventures")
        set("Title", "Work") // This is now available after the earlier rename.
        set("Title", "Projects") // A duplicate draft must preserve both tag identities.
        check(vm.notes.ui.value.catalog.count { it.name == "Projects" } == 1)
        tap("Save and return to tags")
        tap(node { it.actionList.any { action -> action.label?.toString() == "Open tag" } })
        check(field("Title").text.toString() == "Projects")
        set("Title", "")
        tap("Save and return to tags")
        tap(node { it.actionList.any { action -> action.label?.toString() == "Open tag" } })
        check(field("Title").text.toString().isEmpty())
        check(vm.notes.ui.value.catalog.count { it.name == "Projects" } == 1)
        set("Title", "Travel")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tap("Save and return to tags")
        val created = vm.notes.ui.value.catalog.single { it.name == "Travel" }
        check(created.label == "Trip" && created.meaning.startsWith("Weekend trips") && created.color == starterTags[2].color)
        await {
            NoteStore(context).use { store ->
                val (savedNotes, savedTags) = store.load()
                savedTags.any { it == created } && savedTags.none { it.name == "Work" } &&
                    savedNotes.first { it.id == fixtures[0].id }.tags == setOf("Projects", "App")
            }
        }
        stage = "renames survive prompt and note Undo"
        main {
            vm.resetPrompt(PromptTemplate.CHAT)
            val projects = vm.notes.ui.value.catalog.single { it.name == "Projects" }
            vm.updateTag(projects.copy(name = "Delivery", titleDraft = null))
            vm.undoPromptReset()
        }
        check(vm.promptNotes.value.getValue(PromptTemplate.CHAT).tags == setOf("Delivery", "App"))
        tap("Return from tags"); label("Reply statistics"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

        suspend fun deletionChecks() {
            stage = "delete an assigned tag from its menu with an active filter"
            tap("Delivery")
            main {
                vm.notes.setTags(fixtures[1].id, setOf("Delivery", "App"))
                vm.notes.setTags(fixtures[1].id, setOf("App")) // Undo contains the tag being deleted.
                vm.resetPrompt(PromptTemplate.CHAT)
            }
            tap("Settings"); tap("Tags")
            set("Search", "")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            tap("Delivery"); tap("Tag options")
            capture("tag-delete-menu")
            tap("Delete")
            check(vm.notes.ui.value.catalog.none { it.name == "Delivery" })
            check(vm.notes.ui.value.notes.first { it.id == fixtures[0].id }.tags == setOf("App"))
            main { vm.notes.undo() }
            check(vm.notes.ui.value.notes.first { it.id == fixtures[1].id }.tags == setOf("App"))
            main { vm.notes.redo(); vm.undoPromptReset() }
            check(vm.promptNotes.value.getValue(PromptTemplate.CHAT).tags == setOf("App"))
            check(PromptSettings(context).note(PromptTemplate.CHAT).tags == setOf("App"))
            check(!vm.notes.ui.value.systemPrompt.contains("\"Delivery\""))
            tap("Return from tags"); label("Reply statistics"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("First fixture"); label("Second fixture") // Removed filter no longer hides entries.

            stage = "delete an invalid tag draft and every remaining tag"
            tap("Settings"); tap("Tags"); tap("Travel")
            set("Title", "")
            tap("Tag options"); tap("Delete")
            check(vm.notes.ui.value.catalog.none { it.id == created.id })
            main {
                // Reusing a deleted name in the same write batch must not resurrect its identity.
                vm.notes.addTag("Delivery", starterTags.first().color)
                vm.notes.ui.value.catalog.toList().forEach { vm.deleteTag(it.id) }
                vm.notes.undo(); vm.notes.redo()
            }
            check(vm.notes.ui.value.notes.all { it.tags.isEmpty() })
            check(vm.promptNotes.value.values.all { it.tags.isEmpty() })
            await {
                NoteStore(context).use { store ->
                    val (savedNotes, savedTags) = store.load()
                    savedTags.isEmpty() && savedNotes.all { it.tags.isEmpty() } && savedNotes.size == fixtures.size
                }
            }
            label("Nothing matches")
            tap("New tag") // Creation still works when the catalog is empty.
            tap("Tag options"); tap("Delete")
            await { NoteStore(context).use { it.load().second.isEmpty() } }
            tap("Return from tags"); label("Reply statistics"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        deletionChecks()
    } catch (error: Throwable) {
        capture("failure")
        fun dump(node: AccessibilityNodeInfo, depth: Int = 0): String = buildString {
            appendLine("${"  ".repeat(depth)}${node.className} text=${node.text} desc=${node.contentDescription} editable=${node.isEditable} bounds=${bounds(node)} actions=${node.actionList}")
            for (i in 0 until node.childCount) node.getChild(i)?.let { append(dump(it, depth + 1)) }
        }
        uiAutomation.rootInActiveWindow?.let { File(targetContext.getExternalFilesDir(null), "workspace-checks/failure-tree.txt").writeText(dump(it)) }
        throw IllegalStateException("Workspace check failed during $stage", error)
    } finally { main { activity.finish(); models.clear() } }
}
