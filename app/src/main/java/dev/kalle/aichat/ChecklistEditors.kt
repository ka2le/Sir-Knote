package dev.kalle.aichat

// Keep the connected lazy slot with the cursor on Next. Item IDs, saved
// order, history and drag destinations always refer to the original rows.
internal class ChecklistEditors {
    private val slots = mutableMapOf<String, String>()
    private val rows = mutableMapOf<String, String>()
    fun snapshot() = slots.toMap()
    fun row(slot: String) = rows[slot] ?: slot

    fun advance(slot: String, added: String) {
        val previous = row(slot)
        slots[previous] = added
        rows[added] = previous
        slots[added] = slot
        rows[slot] = added
    }
}
