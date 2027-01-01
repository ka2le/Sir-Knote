package dev.kalle.aichat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

internal data class Chat(val id: Long, val title: String, val updated: Long)
internal data class Turn(
    val id: Long, val question: String, val answer: String,
    val state: String, val model: String, val metrics: Metrics?,
    val attachments: List<ChatAttachment> = emptyList(),
    val thinking: String = "",
)
internal data class Metrics(
    val prefillRate: Double?, val generationRate: Double?, val inputTokens: Int?, val outputTokens: Int?,
    val prepMs: Long, val generationMs: Long, val totalMs: Long,
) {
    fun encode() = JSONObject().apply {
        put("prefill", prefillRate); put("speed", generationRate)
        put("input", inputTokens); put("output", outputTokens)
        put("prep", prepMs); put("gen", generationMs); put("total", totalMs)
    }.toString()

    companion object {
        fun read(value: String?): Metrics? = value?.let { raw ->
            val j = JSONObject(raw)
            Metrics(j.optDouble("prefill").takeIf(Double::isFinite), j.optDouble("speed").takeIf(Double::isFinite),
                j.optInt("input", -1).takeIf { it >= 0 }, j.optInt("output", -1).takeIf { it >= 0 },
                j.getLong("prep"), j.getLong("gen"), j.getLong("total"))
        }
    }
}

internal class ChatStore(context: Context) : SQLiteOpenHelper(context, "chats.db", null, 3) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chat(id INTEGER PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE turn(id INTEGER PRIMARY KEY, chat_id INTEGER NOT NULL REFERENCES chat(id) ON DELETE CASCADE,
            question TEXT NOT NULL, answer TEXT NOT NULL DEFAULT '', state TEXT NOT NULL DEFAULT 'interrupted',
            model TEXT NOT NULL, metrics TEXT, attachments TEXT NOT NULL DEFAULT '[]', thinking TEXT NOT NULL DEFAULT '')""")
        db.execSQL("CREATE INDEX turn_chat ON turn(chat_id, id)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE turn ADD COLUMN attachments TEXT NOT NULL DEFAULT '[]'")
        if (oldVersion < 3) db.execSQL("ALTER TABLE turn ADD COLUMN thinking TEXT NOT NULL DEFAULT ''")
    }

    fun chats(): List<Chat> = readableDatabase.rawQuery("SELECT id,title,updated FROM chat ORDER BY updated DESC,id DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Chat(c.getLong(0), c.getString(1), c.getLong(2))) }
    }
    fun turns(chat: Long?): List<Turn> {
        if (chat == null) return emptyList()
        return readableDatabase.rawQuery("SELECT id,question,answer,state,model,metrics,attachments,thinking FROM turn WHERE chat_id=? ORDER BY id",
            arrayOf(chat.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Turn(c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                c.getString(4), Metrics.read(c.getString(5)), readAttachments(c.getString(6)), c.getString(7))) }
        }
    }
    fun begin(chat: Long?, question: String, model: String, attachments: List<ChatAttachment> = emptyList()): Pair<Long, Long> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            val chatId = chat ?: db.insertOrThrow("chat", null, ContentValues().apply {
                put("title", question.ifBlank { attachments.firstOrNull()?.name ?: "New chat" }.lineSequence().first().take(70)); put("updated", now)
            })
            db.execSQL("UPDATE chat SET updated=? WHERE id=?", arrayOf(now, chatId))
            val turn = db.insertOrThrow("turn", null, ContentValues().apply {
                put("chat_id", chatId); put("question", question); put("model", model); put("attachments", encodeAttachments(attachments))
            })
            db.setTransactionSuccessful()
            return chatId to turn
        } finally { db.endTransaction() }
    }
    fun finish(id: Long, answer: String, state: String, model: String, metrics: Metrics?, thinking: String = "") {
        check(writableDatabase.update("turn", ContentValues().apply {
            put("answer", answer); put("state", state); put("model", model); put("metrics", metrics?.encode())
            put("thinking", thinking)
        }, "id=?", arrayOf(id.toString())) == 1) { "The reply could not be saved." }
    }
    fun edit(id: Long, question: Boolean, text: String) {
        writableDatabase.update("turn", ContentValues().apply {
            put(if (question) "question" else "answer", text)
            putNull("metrics")
        }, "id=?", arrayOf(id.toString()))
    }
    fun rename(id: Long, title: String) {
        writableDatabase.execSQL("UPDATE chat SET title=? WHERE id=?", arrayOf<Any>(title, id))
    }
    fun revise(titles: Map<Long, String>, changes: List<Turn>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((id, title) in titles) {
                check(db.update("chat", ContentValues().apply { put("title", title) }, "id=?", arrayOf(id.toString())) == 1)
            }
            for (turn in changes) {
                check(db.update("turn", ContentValues().apply {
                    put("question", turn.question); put("answer", turn.answer); put("metrics", turn.metrics?.encode())
                }, "id=?", arrayOf(turn.id.toString())) == 1)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun deleteChat(id: Long) {
        writableDatabase.delete("chat", "id=?", arrayOf(id.toString()))
    }
}
