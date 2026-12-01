package dev.kalle.aichat

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import java.io.File

internal fun Instrumentation.oneSendChecks(context: Context, largeText: Boolean) = runBlocking {
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    val models = androidx.lifecycle.ViewModelStore()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var vm: ChatViewModel
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    main { vm = ChatViewModel(app); models.put("one-send", vm) }
    val controller = vm.oneSend
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "open"
    fun find(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (test(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { child -> find(child, test)?.let { return it } }
        return null
    }
    fun root(): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow
    }
    suspend fun await(test: () -> Boolean) {
        try { withTimeout(10000) { while (!test()) delay(60) } }
        catch (e: TimeoutCancellationException) { error("Await failed at $stage: people=${controller.state.value.split?.people?.map { it.name }}, focus=${controller.state.value.focus}") }
    }
    suspend fun label(text: String): AccessibilityNodeInfo = try { withTimeout(10000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            found = root()?.let { find(it) { n -> n.text?.toString() == text || n.contentDescription?.toString() == text } }
            if (found == null) delay(80)
        }
        found
    } } catch (e: TimeoutCancellationException) { error("Missing label $text at $stage") }
    fun tap(node: AccessibilityNodeInfo) {
        val rect = Rect().also(node::getBoundsInScreen)
        check(!rect.isEmpty) { "Empty hit target at $stage" }
        val time = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(time, time + action * 50L,
            action, rect.exactCenterX(), rect.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
    }
    fun fullyVisible(node: AccessibilityNodeInfo, rect: Rect): Boolean {
        if (rect.isEmpty || !node.isVisibleToUser) return false
        var parent = node.parent
        while (parent != null) {
            if (parent.isScrollable && !parent.isEditable) {
                val viewport = Rect().also(parent::getBoundsInScreen)
                if (!viewport.contains(rect)) return false
            }
            parent = parent.parent
        }
        return true
    }
    suspend fun tap(text: String) {
        waitForIdleSync(); delay(120)
        repeat(12) { attempt ->
            val node = root()?.let { find(it) { n -> n.text?.toString() == text || n.contentDescription?.toString() == text } }
            val rect = node?.let { Rect().also(it::getBoundsInScreen) }
            if (node != null && rect != null && fullyVisible(node, rect)) { tap(node); delay(180); return }
            if (attempt == 0 && node?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) == true) {
                delay(600)
            } else {
                val action = if (text == "Title") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                root()?.let { find(it) { n -> n.actionList.any { it.id == action } } }?.performAction(action)
                delay(400)
            }
        }
        error("Could not reveal $text at $stage")
    }
    suspend fun set(text: String, value: String) {
        tap(text)
        var field = label(text)
        while (!field.isEditable) field = field.parent ?: error("No field: $text")
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        delay(120)
    }
    suspend fun capture(name: String) {
        waitForIdleSync(); delay(180)
        val dir = File(targetContext.getExternalFilesDir(null), "onesend-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name${if (largeText) "-large" else ""}.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    suspend fun hideKeyboard() {
        main {
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        delay(350)
    }
    suspend fun scroll() {
        val node = root()?.let { find(it) { n -> n.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } } }
        node?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        delay(250)
    }
    fun missing(text: String) = root()?.let { find(it) { n -> n.text?.toString() == text || n.contentDescription?.toString() == text } } == null
    fun pointer(action: Int, down: Long, at: Long, x: Float, y: Float) =
        MotionEvent.obtain(down, at, action, x, y, 0).also { sendPointerSync(it); it.recycle() }
    // Hold a name before moving; a normal swipe remains list scrolling.
    suspend fun drag(from: AccessibilityNodeInfo, to: AccessibilityNodeInfo, hold: Long = 650) {
        val a = Rect().also(from::getBoundsInScreen); val b = Rect().also(to::getBoundsInScreen)
        val time = android.os.SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, time, time, a.exactCenterX(), a.exactCenterY())
        delay(hold)
        for (i in 1..14) {
            pointer(MotionEvent.ACTION_MOVE, time, time + hold + i * 30L, a.exactCenterX(), a.exactCenterY() + (b.exactCenterY() - a.exactCenterY()) * i / 14f)
            delay(20)
        }
        pointer(MotionEvent.ACTION_UP, time, time + hold + 15 * 30L, a.exactCenterX(), b.exactCenterY())
        delay(250)
    }
    suspend fun longPress(node: AccessibilityNodeInfo) {
        val rect = Rect().also(node::getBoundsInScreen)
        val time = android.os.SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, time, time, rect.exactCenterX(), rect.exactCenterY())
        delay(900)
        pointer(MotionEvent.ACTION_UP, time, time + 900, rect.exactCenterX(), rect.exactCenterY())
        delay(250)
    }
    fun split() = controller.state.value.split!!
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (largeText) 1.3f else 1f)) {
                PlaygroundScreen(vm, {}, {}, {})
            }
        } } }
        label("Playground")
        // The Playground list may need scrolling on a short screen or at large text sizes.
        if (root()?.let { find(it) { n -> n.text?.toString() == "OneSend" } } == null) scroll()
        tap("OneSend"); label("Everyone sends once."); capture("empty")
        tap("New split")
        await { controller.state.value.split != null && controller.state.value.focus == null }
        stage = "title and people typed straight into the list"
        set("Title", "Pizza night")
        await { split().title == "Pizza night" }
        listOf("Alex", "Sam", "Jo", "Lea", "Max").forEach { name ->
            tap("Add person"); set("New person name", name)
            await { split().people.last().name == name }
        }
        // An added row left empty disappears when focus leaves it.
        stage = "empty person added"
        tap("Add person"); await { split().people.size == 6 }
        stage = "empty person loses focus to title"
        set("Title", "Pizza night")
        stage = "empty person cleanup after title focus"
        await { split().people.size == 5 }
        capture("people")
        stage = "link selection, cancel, and unlink"
        check(missing("Link Jo with someone")); check(missing("Link Sam with someone"))
        tap("Jo"); label("Link Jo with someone"); check(missing("Link Sam with someone"))
        tap("Sam"); label("Link Sam with someone"); check(missing("Link Jo with someone"))
        tap("Jo"); tap("Link Jo with someone")
        label("Select link"); label("Link Jo with Sam")
        label("Add expense paid by Jo"); label("Add expense paid by Sam")
        check(missing("Cancel"))
        check(missing("Link Jo with Jo"))
        capture("link-choosing")
        tap("Cancel linking Jo")
        check(split().people.all { it.group == null })
        tap("Jo"); tap("Link Jo with someone")
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        delay(200)
        check(missing("Select link")); check(split().people.all { it.group == null })
        tap("Jo"); tap("Link Jo with someone"); tap("Link Jo with Sam")
        await { split().people.filter { it.name in listOf("Sam", "Jo") }.map { it.group }.let { it.distinct().size == 1 && it[0] != null } }
        check(missing("Select link"))
        check(missing("Link Sam with someone"))
        tap("Jo"); tap("Unlink Jo from Sam")
        await { split().people.all { it.group == null } }
        stage = "a normal swipe on a name scrolls without linking"
        drag(label("Jo"), label("Sam"), hold = 0)
        check(split().people.all { it.group == null })
        stage = "link by holding and dragging a name"
        drag(label("Jo"), label("Sam"))
        await { split().people.filter { it.name in listOf("Sam", "Jo") }.map { it.group }.let { it.distinct().size == 1 && it[0] != null } }
        check(split().ordered().map { it.name } == listOf("Alex", "Sam", "Jo", "Lea", "Max"))
        hideKeyboard()
        check(missing("Unlink Jo from Sam"))
        check(missing("Unlink Sam from Jo")); tap("Sam"); label("Unlink Sam from Jo"); capture("linked")
        stage = "second group and joining an existing group"
        tap("Max"); tap("Link Max with someone"); tap("Lea")
        await { split().people.filter { it.name in listOf("Lea", "Max") }.map { it.group }.let { it.distinct().size == 1 && it[0] != null } }
        capture("two-groups")
        check(missing("Link Max with someone"))
        tap("Max"); tap("Unlink Max from Lea")
        await { split().people.filter { it.name in listOf("Lea", "Max") }.all { it.group == null } }
        tap("Max"); tap("Link Max with someone"); tap("Link Max with Sam")
        await { split().people.filter { it.name in listOf("Sam", "Jo", "Max") }.map { it.group }.distinct().size == 1 }
        check(split().people.first { it.name == "Lea" }.group == null)
        tap("Max"); tap("Unlink Max from Sam, Jo")
        await { split().people.first { it.name == "Max" }.group == null }
        stage = "expense entry under its payer"
        tap("Add expense paid by Alex")
        await { split().expenses.size == 1 && controller.state.value.focus == null }
        set("Amount", "100"); set("Description", "Pizza")
        await { split().expenses.single().let { it.amount == "100" && it.title == "Pizza" && it.payer == split().people[0].id && it.everyone } }
        tap("Choose who shares Pizza"); tap("Share with Jo")
        check(split().expenses.single().members.size == 4)
        check(!split().expenses.single().everyone)
        capture("subset")
        tap("Share with Jo")
        check(split().expenses.single().members.size == 5)
        tap("Done"); await { split().editing == null }
        // A fresh controller reads the same split back from storage.
        check(OneSendController(context, scope).state.value.split == split())
        capture("expenses")
        stage = "settle toggles rows under each person"
        tap("Settle")
        await { split().plan != null }
        label("3 of 3 sends left"); label("80.00 kr to send")
        label("Hide settle")
        capture("pizza")
        tap("Paid: Sam + Jo")
        await { split().paid.size == 1 }
        label("2 of 3 sends left"); label("40.00 kr to send")
        capture("paid")
        stage = "paid persistence and edit lock"
        check(OneSendController(context, scope).state.value.split == split())
        val before = split()
        main { controller.addExpense(before.people[0].id) }
        check(split() == before)
        main { controller.error(null) }
        label("Unmark paid sends to change people or amounts.")
        tap("Paid: Sam + Jo")
        await { !split().locked }
        stage = "editing recalculates the shown settlement"
        set("Amount", "120")
        await { split().plan != null && split().expenses.single().amount == "120" }
        label("96.00 kr to send")
        stage = "removal and Undo"
        val beforeRemoval = split()
        main { controller.removeExpense(beforeRemoval.expenses.single().id) }
        label("Expense removed"); tap("UNDO")
        await { split() == beforeRemoval }
        main { controller.removePerson(beforeRemoval.people.last().id) }
        label("Person removed"); tap("UNDO")
        await { split() == beforeRemoval }
        stage = "hide settle"
        tap("Settle"); label("Settle"); check(missing("3 of 3 sends left"))
        tap("Settle"); label("3 of 3 sends left")
        val pizza = split().id

        stage = "forwarding and dependencies"
        main {
            controller.create()
            controller.update(true) { it.copy(title = "Forwarding", people = List(3) { i -> SendPerson("f$i", listOf("Alex", "Bea", "Chris")[i]) },
                expenses = listOf(SendExpense(title = "Dinner", amount = "160", payer = "f0"), SendExpense(title = "Tickets", amount = "140", payer = "f1")), settle = true) }
        }
        await { split().plan != null }
        hideKeyboard()
        val plan = split().plan!!
        val first = plan.payments.first(); val last = plan.payments.last()
        label("After Chris sends"); capture("forwarding")
        main { controller.paid(last.key) }
        check(split().paid.isEmpty())
        main { controller.error(null) }
        tap("Paid: ${split().unitName(plan.unit(first.from))}")
        await { split().paid.size == 1 }
        tap("Paid: ${split().unitName(plan.unit(last.from))}")
        await { split().paid.size == 2 }
        label("All settled")
        capture("settled")
        tap("Split options"); label("Copy Group"); label("Copy Split"); capture("split-menu"); tap("Copy Split")
        var copied = ""
        main { copied = activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }
        check(copied.contains("OneSend · Forwarding") && copied.contains("0/2 payments left") && copied.contains("[Paid]"))

        stage = "overview, filters, copy group, delete and Undo"
        tap("Saved splits"); label("Forwarding"); label("Complete"); label("3 left to settle"); capture("library")
        tap("Complete"); await { missing("Pizza night") }; label("Forwarding")
        tap("All"); label("Pizza night")
        longPress(label("Pizza night")); tap("Copy Group")
        await { split().id != pizza && split().expenses.isEmpty() }
        check(split().people.map { it.name } == listOf("Alex", "Sam", "Jo", "Lea", "Max"))
        check(split().people.filter { it.name in listOf("Sam", "Jo") }.map { it.group }.distinct().single() != null)
        capture("copied")
        tap("Saved splits")
        val count = controller.state.value.splits.size
        longPress(label("Forwarding")); tap("Delete")
        label("Split deleted"); await { controller.state.value.splits.size == count - 1 }
        tap("UNDO"); await { controller.state.value.splits.size == count }; label("Forwarding")
        tap("Back to split")

        stage = "seven-person case"
        main {
            controller.create()
            controller.update(true) { it.copy(title = "Seven friends", people = List(7) { i -> SendPerson("s$i", listOf("Alex", "Bea", "Chris", "Dani", "Eva", "Finn", "Gus")[i]) },
                expenses = listOf(SendExpense(amount = "1000", payer = "s0"), SendExpense(amount = "400", payer = "s1")), settle = true) }
        }
        await { split().plan != null }
        hideKeyboard()
        check(split().plan!!.payments.all { it.amount == 20000L })
        label("5 of 5 sends left")
        capture("seven")
        stage = "new split directly from the split toolbar"
        val previous = split()
        tap("New split")
        await { split().id != previous.id && controller.state.value.focus == null }
        check(split().title.isBlank() && split().people.isEmpty() && split().expenses.isEmpty())
        check(controller.state.value.splits.find { it.id == previous.id } == previous)
        label("Title"); label("Add person"); label("Saved splits")
        capture("new-from-toolbar")
        stage = "linked charges stay below both names and return to their payers"
        main { controller.update(true) { it.copy(title = "Shared charges", people = listOf(
            SendPerson("a", "Alex"), SendPerson("b", "Bea"), SendPerson("c", "Chris"))) } }
        tap("Add expense paid by Alex")
        await { split().expenses.size == 1 && controller.state.value.focus == null }
        set("Amount", "20"); set("Description", "Dinner")
        tap("Alex"); tap("Link Alex with someone"); tap("Bea")
        await { split().people.take(2).all { it.group != null } }
        hideKeyboard()
        fun top(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen).top
        check(top(label("Dinner")) > top(label("Bea")))
        check(missing("Unlink Alex from Bea")); check(missing("Unlink Bea from Alex"))
        capture("shared-charges")
        tap("Add expense paid by Bea")
        await { split().expenses.size == 2 && controller.state.value.focus == null }
        check(split().expenses.last().payer == "b")
        val focusedAmount = root()?.let { find(it) { n -> n.isEditable && n.isFocused } } ?: error("New amount is not focused")
        check(focusedAmount.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "30")
        }))
        await { split().expenses.last().amount == "30" }
        main { controller.expense(split().expenses.last().copy(title = "Tickets")) }
        hideKeyboard()
        check(top(label("Dinner")) > top(label("Bea")))
        check(top(label("Tickets")) > top(label("Bea")))
        val shared = split()
        check(OneSendController(context, scope).state.value.split == shared)
        capture("shared-charges-added")
        tap("Alex"); tap("Unlink Alex from Bea"); hideKeyboard()
        await { split().people.all { it.group == null } }
        check(split().expenses == shared.expenses)
        check(top(label("Alex")) < top(label("Dinner")))
        check(top(label("Dinner")) < top(label("Bea")))
        check(top(label("Bea")) < top(label("Tickets")))
        check(split().total == 5000L)
        capture("charges-unlinked")
        stage = "add a person after Settle and recover from the empty-name validation"
        main {
            controller.create()
            controller.update(true) { it.copy(title = "Late arrivals", people = listOf(
                SendPerson("late0", "Alex"), SendPerson("late1", "Bea"), SendPerson("late2", "Chris")),
                expenses = listOf(SendExpense(title = "Everyone dinner", amount = "100", payer = "late0"),
                    SendExpense(title = "Two tickets", amount = "20", payer = "late0", everyone = false,
                        members = setOf("late0", "late1"))), settle = true) }
        }
        await { split().plan != null }
        val originalExpenses = split().expenses
        tap("Add person")
        await { split().people.size == 4 && controller.state.value.problem != null }
        check(split().settle && split().plan == null)
        set("New person name", "Dana")
        await { split().plan != null && controller.state.value.problem == null }
        check(split().plan!!.units.map { it.share } == listOf(3500L, 3500L, 2500L, 2500L))
        check(split().expenses == originalExpenses)
        check(split().plan!!.payments.single { it.from == "p:${split().people.last().id}" }.amount == 2500L)
        hideKeyboard()
        label("85.00 kr to send")
        check(OneSendController(context, scope).state.value.split == split())
        capture("late-arrival")
        stage = "adding and abandoning another name recalculates the existing settlement"
        val beforeEmptyPerson = split()
        tap("Add person")
        await { controller.state.value.problem != null }
        tap("Settle")
        await { split().people.size == 4 && !split().settle }
        tap("Settle")
        await { split().people.size == 4 && split().plan != null }
        check(split().plan == beforeEmptyPerson.plan)
        stage = "renaming a paid sender retains paid marks and the plan"
        val beforeRename = split()
        main {
            controller.paid(beforeRename.plan!!.payments.first().key)
            controller.rename(beforeRename.people.last().id, "Dani")
        }
        check(split().paid == setOf(beforeRename.plan!!.payments.first().key))
        check(split().plan == beforeRename.plan)
        check(OneSendController(context, scope).state.value.split == split())

        stage = "long names and scrolling"
        main {
            controller.create()
            controller.update(true) { it.copy(title = "Weekend with a very long split name", people = List(22) { i -> SendPerson("l$i", "Participant $i with a long family name") },
                expenses = listOf(SendExpense(title = "Supplies and food for the whole weekend", amount = "222.22", payer = "l0"))) }
        }
        hideKeyboard()
        label("Supplies and food for the whole weekend")
        capture("long-people")
        repeat(16) { if (missing("Participant 21 with a long family name") || missing("Add person")) scroll() }
        label("Participant 21 with a long family name")
        label("Add person")
        capture("long-end")
        tap("Back to Playground")
        await { !vm.oneSendOpen.value }; label("Playground")
    } catch (t: Throwable) {
        capture("failure")
        throw AssertionError("OneSend stage: $stage", t)
    } finally {
        scope.cancel()
        main { activity.finish(); models.clear() }
    }
}
