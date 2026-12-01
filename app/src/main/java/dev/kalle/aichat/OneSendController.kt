package dev.kalle.aichat

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * [focus] is a one-shot request for the list: "title", "person:<id>" or "amount:<id>".
 * [problem] explains why the shown settlement cannot be calculated yet; it is inline, not an error.
 */
internal data class SendBook(val splits: List<SendSplit> = emptyList(), val current: String? = null,
    val busy: Boolean = false, val error: String? = null, val undo: SendSplit? = null, val notice: String? = null,
    val problem: String? = null, val focus: String? = null, val removed: Pair<Int, SendSplit>? = null) {
    val split get() = splits.find { it.id == current }
}

internal class OneSendController(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("one-send", 0)
    private val mutable = MutableStateFlow(load())
    val state = mutable.asStateFlow()
    private var calculation: Job? = null

    private fun load(): SendBook = try {
        val json = prefs.getString("book", null)?.let(::JSONObject)
        if (json == null) SendBook() else {
            val splits = json.getJSONArray("splits").let { rows -> List(rows.length()) { decodeSend(rows.getJSONObject(it)) } }
            SendBook(splits, json.optString("current").takeIf { id -> splits.any { it.id == id } })
        }
    } catch (_: Exception) {
        prefs.edit().putString("unreadable-book", prefs.getString("book", null)).apply()
        SendBook(error = "Saved OneSend splits could not be read. The saved data has been retained.")
    }

    private fun save(book: SendBook) {
        mutable.value = book
        prefs.edit().putString("book", JSONObject().put("version", 2).put("current", book.current)
            .put("splits", JSONArray(book.splits.map { it.encodeSend() })).toString()).apply()
    }
    private fun fresh(book: SendBook) = book.copy(busy = false, error = null, undo = null, notice = null, problem = null, removed = null)

    fun create() {
        calculation?.cancel()
        val split = SendSplit(updated = System.currentTimeMillis())
        save(fresh(mutable.value).copy(splits = mutable.value.splits + split, current = split.id, focus = "title"))
    }
    fun open(id: String) {
        calculation?.cancel()
        save(fresh(mutable.value).copy(current = id, focus = null))
    }
    /** Starts a new split with the same people and links, and no expenses. */
    fun copyGroup(id: String) {
        val source = mutable.value.splits.find { it.id == id } ?: return
        calculation?.cancel()
        val split = source.copyGroup()
        save(fresh(mutable.value).copy(splits = mutable.value.splits + split, current = split.id, focus = "title"))
    }
    fun delete(id: String) {
        val index = mutable.value.splits.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        if (mutable.value.current == id) calculation?.cancel()
        val book = mutable.value
        save(fresh(book).copy(splits = book.splits.filterNot { it.id == id }, current = book.current.takeUnless { it == id },
            removed = index to book.splits[index], notice = "Split deleted", focus = null))
    }

    fun update(financial: Boolean = false, change: (SendSplit) -> SendSplit) {
        val old = mutable.value.split ?: return
        try {
            val next = (if (financial) old.financialEdit(change) else change(old)).copy(updated = System.currentTimeMillis())
            if (financial) calculation?.cancel()
            save(mutable.value.copy(splits = mutable.value.splits.map { if (it.id == old.id) next else it },
                busy = if (financial) false else mutable.value.busy, problem = if (financial) null else mutable.value.problem,
                error = null, undo = null, notice = null, removed = null))
        } catch (e: IllegalStateException) { error(e.message ?: "Unable to change this split.") }
    }
    fun error(message: String?) { mutable.value = mutable.value.copy(error = message) }
    fun dismissNotice() { mutable.value = mutable.value.copy(notice = null, undo = null, removed = null) }
    fun focused() { if (mutable.value.focus != null) mutable.value = mutable.value.copy(focus = null) }

    /** Inserts an empty person after [after] (or last) and asks the list to focus its name. */
    fun addPerson(after: String? = null) {
        val person = SendPerson()
        update(true) { old ->
            val index = old.people.indexOfFirst { it.id == after }
            old.copy(people = if (index < 0) old.people + person else old.people.toMutableList().apply { add(index + 1, person) })
        }
        if (mutable.value.split?.people?.any { it.id == person.id } == true) mutable.value = mutable.value.copy(focus = "person:${person.id}")
    }
    /** Adds an expense paid by [payer], shared by everyone, and asks the list to focus its amount. */
    fun addExpense(payer: String) {
        val expense = SendExpense(payer = payer)
        update(true) { old -> old.copy(expenses = old.expenses + expense) }
        if (mutable.value.split?.expenses?.any { it.id == expense.id } == true) mutable.value = mutable.value.copy(focus = "amount:${expense.id}")
    }
    /** Keep existing plans and paid marks; retry a pending settlement as a new name is entered. */
    fun rename(id: String, name: String) {
        val split = mutable.value.split ?: return
        update(financial = split.plan == null && !split.locked) { old ->
            old.copy(people = old.people.map { if (it.id == id) it.copy(name = name) else it })
        }
    }
    fun expense(expense: SendExpense) = update(true) { old -> old.copy(expenses = old.expenses.map { if (it.id == expense.id) expense else it }) }
    fun link(source: String, target: String) {
        val split = mutable.value.split ?: return
        if (split.link(source, target) != split) update(true) { it.link(source, target) }
    }
    fun unlink(id: String) = update(true) { it.unlink(id) }
    fun toggleEditing(id: String) = update { it.copy(editing = if (it.editing == id) null else id) }
    fun toggleSettle() = update { it.copy(settle = !it.settle) }

    // Rows created by + or the cash key are dropped silently if left empty.
    fun prunePerson(id: String) {
        val split = mutable.value.split ?: return
        val person = split.people.find { it.id == id } ?: return
        if (split.locked || person.name.isNotBlank() || split.expenses.any { it.payer == id }) return
        update(true) { old -> old.copy(people = old.people.filterNot { it.id == id }, expenses = old.expenses.map { it.copy(members = it.members - id) }) }
    }
    fun pruneExpense(id: String) {
        val split = mutable.value.split ?: return
        val expense = split.expenses.find { it.id == id } ?: return
        if (split.locked || expense.amount.isNotBlank() || expense.title.isNotBlank()) return
        update(true) { old -> old.copy(expenses = old.expenses.filterNot { it.id == id }, editing = old.editing.takeUnless { it == id }) }
    }

    private fun remove(message: String, change: (SendSplit) -> SendSplit) {
        val before = mutable.value.split ?: return
        update(true, change)
        if (mutable.value.split != before) mutable.value = mutable.value.copy(undo = before, notice = message)
    }
    /** A person's expenses live under them in the list, so they go too (Undo restores both). */
    fun removePerson(id: String) = remove("Person removed") { old -> old.copy(people = old.people.filterNot { it.id == id },
        expenses = old.expenses.filterNot { it.payer == id }.map { it.copy(members = it.members - id) },
        editing = old.editing.takeIf { e -> old.expenses.any { it.id == e && it.payer != id } }).let { it.unlink(id) } }
    fun removeExpense(id: String) = remove("Expense removed") { old ->
        old.copy(expenses = old.expenses.filterNot { it.id == id }, editing = old.editing.takeUnless { it == id }) }
    fun undo() {
        val book = mutable.value
        book.removed?.let { (index, split) ->
            save(book.copy(splits = book.splits.toMutableList().apply { add(index.coerceAtMost(size), split) }, removed = null, notice = null,
                current = book.current ?: split.id))
            return
        }
        val before = book.undo ?: return
        if (book.split?.locked == true) return
        calculation?.cancel()
        save(book.copy(splits = book.splits.map { if (it.id == before.id) before else it }, busy = false, undo = null, notice = null, problem = null))
    }
    fun paid(key: String) = update { it.markPaid(key) }
    fun settle() {
        val split = mutable.value.split ?: return
        if (split.plan != null || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, problem = null)
        calculation = scope.launch {
            val result = withContext(Dispatchers.Default) { runCatching { settleOneSend(split) } }
            if (mutable.value.current != split.id || mutable.value.split?.let { it.people != split.people || it.expenses != split.expenses } != false) {
                mutable.value = mutable.value.copy(busy = false); return@launch
            }
            // Stored directly so a pending Undo notice survives the live recalculation.
            result.fold(onSuccess = { plan -> val book = mutable.value
                    save(book.copy(splits = book.splits.map { if (it.id == split.id) it.copy(plan = plan) else it })) },
                onFailure = { mutable.value = mutable.value.copy(problem = it.message ?: "This split cannot be settled yet.") })
            mutable.value = mutable.value.copy(busy = false)
        }
    }
}
