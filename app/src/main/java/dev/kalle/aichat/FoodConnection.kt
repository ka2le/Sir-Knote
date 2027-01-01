package dev.kalle.aichat

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The notes editor already has a single ordered writer. While it is live, compare against the
 * editor's latest accepted state (which can be ahead of SQLite) and queue the change there.
 * The gate covers controller startup, pending final saves on close and calls made without a UI.
 */
internal class FoodConnection private constructor() {
    private val gate = Mutex()
    private var editor: NotesController? = null

    suspend fun open(controller: NotesController, load: suspend () -> Unit) = gate.withLock {
        editor?.takeIf { it.isClosing }?.writerFinished?.await()
        load()
        editor = controller
    }

    suspend fun detach(controller: NotesController) = gate.withLock {
        if (editor === controller) editor = null
    }

    suspend fun call(context: Context, method: String, request: JSONObject): String = gate.withLock {
        val active = editor
        if (active != null) {
            while (!active.isClosing) {
                val snapshot = active.ui.value.notes
                val result = FoodWire.handle(method, request, snapshot)
                val note = result.save ?: return@withLock result.response
                val before = snapshot.find { it.id == note.id }
                val flushed = withContext(Dispatchers.Main.immediate) { active.acceptFoodChange(before, note) }
                if (flushed != null) {
                    flushed.await()
                    return@withLock result.response
                }
                // An edit landed while decoding the request. Re-evaluate the revision, or read
                // the settled database below when the controller is closing.
            }
            active.writerFinished.await()
        }
        NoteStore(context).use { store ->
            val candidates = when (method) {
                "create" -> emptyList()
                "catalog" -> store.foodNotes(null)
                "read", "apply" -> store.foodNotes(request.getString("id"))
                else -> throw IllegalArgumentException("Unknown food-list operation")
            }
            val result = FoodWire.handle(method, request, candidates)
            result.save?.let { store.write(listOf(NoteChange(it.id, it)), emptyList()) }
            result.response
        }
    }

    companion object {
        private val instances = mutableMapOf<String, FoodConnection>()
        fun get(context: Context): FoodConnection = synchronized(instances) {
            instances.getOrPut(context.getDatabasePath("notes.db").absolutePath) { FoodConnection() }
        }
    }
}
