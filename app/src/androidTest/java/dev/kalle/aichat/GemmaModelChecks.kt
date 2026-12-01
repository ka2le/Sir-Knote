package dev.kalle.aichat

import android.app.Activity
import android.app.Instrumentation
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Opt-in model audits. The explicit noteSummaries flow fills derived metadata through the production controller. */
open class GemmaModelChecks : Instrumentation() {
    private var args = Bundle()
    override fun onCreate(arguments: Bundle) { args = arguments; start() }
    override fun onStart() = runBlocking {
        val results = JSONArray()
        val output = File(targetContext.cacheDir, "gemma4-audit-results.json")
        val engine = Inference(targetContext)
        try {
            if (args.getString("flow") == "noteSummaries") {
                generateExistingSummaries(engine)
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: existing notes summarised through the actual background controller.\n") })
                return@runBlocking
            }
            if (args.getString("replay") == "true") {
                val saved = JSONArray(output.readText())
                for (i in 0 until saved.length()) {
                    val row = saved.getJSONObject(i)
                    val originalPassed = row.getBoolean("passed")
                    try {
                        check(!row.optBoolean("limited")) { "Response was cut short" }
                        validate(row, row.getString("answer"))
                        row.put("passed", true)
                        if (!originalPassed) {
                            row.put("original_passed", false).put("original_error", row.optString("error"))
                                .put("review", "Accepted by the updated Android parser when replaying the saved reply; no model resampling.")
                            row.remove("error")
                        }
                    } catch (e: Exception) { row.put("passed", false).put("error", e.message) }
                    row.put("replayed_on_device", true)
                }
                File(targetContext.cacheDir, "gemma4-audit-replayed.json").writeText(saved.toString(2))
                val passed = (0 until saved.length()).count { saved.getJSONObject(it).getBoolean("passed") }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nON-DEVICE REPLAY OF RETAINED MODEL REPLIES: $passed/${saved.length()} passed\n") })
                return@runBlocking
            }
            if (args.getString("flow") == "shopping") {
                val row = shoppingFlow()
                File(targetContext.cacheDir, "gemma4-shopping-flow.json").writeText(row.toString(2))
                finish(if (row.getBoolean("passed")) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                    Bundle().apply { putString("stream", "\nSHOPPING CONTROLLER + REAL GEMMA + UNDO: ${row.getBoolean("passed")} ${row.optString("error")}\n") })
                return@runBlocking
            }
            val prefs = targetContext.getSharedPreferences("chat", 0)
            val uri = args.getString("model") ?: requireNotNull(prefs.getString("uri", null)) { "Select a local model first." }
            val model = ModelFile(Uri.parse(uri), prefs.getString("name", "Gemma audit") ?: "Gemma audit", uri.endsWith(".gguf"))
            val cases = JSONArray(context.assets.open("cases.json").bufferedReader().use { it.readText() })
            for (i in 0 until cases.length()) {
                val case = cases.getJSONObject(i)
                if (args.getString("filter", "").split(',').none { case.getString("id").contains(it) }) continue
                val id = case.getString("id")
                sendStatus(1, Bundle().apply { putString("stream", "\nRUN $id\n") })
                val stop = StopRequest()
                val started = System.nanoTime()
                val row = JSONObject(case.toString()).put("model", model.name)
                try {
                    val result = engine.generate(model, emptyList(), case.getString("input"), stop, {}, {},
                        PromptMode.valueOf(case.getString("mode")), case.getString("system"))
                    row.put("answer", result.answer).put("limited", result.limited)
                    check(!result.limited) { "Response was cut short" }
                    validate(case, result.answer)
                    row.put("passed", true)
                } catch (e: Exception) {
                    row.put("passed", false).put("error", e.message ?: e.javaClass.simpleName)
                } finally { stop.stop() }
                row.put("seconds", (System.nanoTime() - started) / 1e9)
                results.put(row)
                output.writeText(results.toString(2))
                sendStatus(1, Bundle().apply { putString("stream", "\n${if (row.getBoolean("passed")) "PASS" else "FAIL"} $id ${row.optString("error")}\n") })
            }
            val passed = (0 until results.length()).count { results.getJSONObject(it).getBoolean("passed") }
            finish(if (passed == results.length()) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                Bundle().apply { putString("stream", "\nREAL MODEL AUDIT: $passed/${results.length()} passed; ${output.absolutePath}\n") })
        } catch (e: Exception) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", e.stackTraceToString()) })
        } finally { engine.release() }
    }

    private suspend fun generateExistingSummaries(engine: Inference) {
        val prefs = targetContext.getSharedPreferences("chat", 0)
        val uri = requireNotNull(prefs.getString("uri", null))
        val model = ModelFile(Uri.parse(uri), prefs.getString("name", "Local model")!!, prefs.getBoolean("gguf", false))
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
        val controller = withContext(Dispatchers.Main) { NotesController(targetContext, scope, engine) }
        val output = File(targetContext.cacheDir, "note-summary-results.json")
        try {
            val before = kotlinx.coroutines.withTimeout(20000) { controller.ui.first { it.ready }.notes.filter { it.hasContent && it.promptTemplate == null } }
            val ids = before.map { it.id }.toSet()
            withContext(Dispatchers.Main) {
                controller.useKeepLinks(KeepVault(targetContext).load().links.map { it.localId }.toSet())
                controller.useRuntime(model, false)
            }
            var completed = -1
            kotlinx.coroutines.withTimeout(15 * 60 * 1000L) {
                while (true) {
                    val state = controller.ui.first { s -> s.failed.isNotEmpty() || s.notes.count { it.id in ids && !it.needsSummary } > completed }
                    val current = state.notes.filter { it.id in ids }
                    completed = current.count { !it.needsSummary }
                    val rows = current.map { n -> JSONObject().put("id", n.id).put("before", JSONObject(before.single { it.id == n.id }.encode()))
                        .put("after", JSONObject(n.encode())) }
                    output.writeText(JSONObject().put("model", model.name).put("rows", JSONArray(rows)).put("completed", completed)
                        .put("total", ids.size).put("failures", JSONObject(state.failed)).toString(2))
                    sendStatus(1, Bundle().apply { putString("stream", "\nSUMMARIES $completed/${ids.size}\n") })
                    check(state.failed.isEmpty()) { "Summary generation failed: ${state.failed}" }
                    if (completed == ids.size) break
                }
            }
        } finally {
            withContext(Dispatchers.Main) { controller.close() }
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    private suspend fun shoppingFlow(): JSONObject {
        val root = File(targetContext.cacheDir, "gemma-shopping-${newId()}").apply { mkdirs() }
        val isolated = object : android.content.ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = targetContext.getSharedPreferences("${root.name}-$name", mode)
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?) =
                android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, handler: android.database.DatabaseErrorHandler?) =
                android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, handler)
        }
        val selected = targetContext.getSharedPreferences("chat", 0)
        isolated.getSharedPreferences("chat", 0).edit().putString("uri", selected.getString("uri", null))
            .putString("name", selected.getString("name", "Gemma audit")).putBoolean("gguf", selected.getBoolean("gguf", false))
            .putString("workspaceTab", "NOTES").commit()
        val settings = PromptSettings(isolated)
        PromptSettings(targetContext).all().forEach { (key, text) -> settings.save(key, text) }
        val app = object : android.app.Application() { init { attachBaseContext(isolated) } }
        val models = androidx.lifecycle.ViewModelStore()
        val vm = withContext(Dispatchers.Main) { ChatViewModel(app).also { models.put("shopping", it) } }
        val row = JSONObject().put("id", "shopping-actual-controller").put("passed", false)
        try {
            withTimeout(20000) { vm.notes.ui.first { it.ready } }
            withTimeout(20000) { vm.ui.first { !it.busy } }
            val cases = JSONArray(context.assets.open("cases.json").bufferedReader().use { it.readText() })
            val case = (0 until cases.length()).map { cases.getJSONObject(it) }.first { it.getString("id") == "shopping-original" }
            val input = JSONObject(case.getString("input"))
            val products = input.getJSONObject("products")
            val preserved = input.getJSONObject("preserved_rows")
            val texts = (products.keys().asSequence() + preserved.keys().asSequence()).sortedBy { it.substringAfter('_').toInt() }
                .map { if (products.has(it)) products.getString(it) else preserved.getString(it) }.toList()
            val sections = input.getJSONArray("store_sections")
            val original = withContext(Dispatchers.Main) {
                val routeId = vm.notes.createChecklist((0 until sections.length()).map { sections.getString(it) })!!
                vm.notes.metadata(routeId) { it.copy(listKind = "store_order", title = input.getJSONObject("store_note").getString("title")) }
                vm.notes.setTags(routeId, emptySet())
                val shoppingId = vm.notes.createChecklist(texts)!!
                vm.notes.metadata(shoppingId) { it.copy(listKind = "shopping", title = "The shopping list", storeOrderId = routeId) }
                vm.notes.setTags(shoppingId, emptySet())
                vm.notes.ui.value.openNote!!.also { vm.sortShoppingList(shoppingId) }
            }
            val state = withTimeout(180000) { vm.ui.first { !it.busy } }
            check(state.error == null) { state.error.orEmpty() }
            val sorted = vm.notes.ui.value.openNote!!.items
            row.put("sorted_items", JSONArray(sorted.map { it.text }))
            check(sorted.map { it.text } == listOf("Äpplen", "Mjölk", "Grädde", "Edamame", "Porridge", "--- övrigt ---")) { "Actual controller produced ${sorted.map { it.text }}" }
            withContext(Dispatchers.Main) { vm.undoTask() }
            withTimeout(20000) { vm.ui.first { !it.busy } }
            check(vm.notes.ui.value.openNote!!.items == original.items) { "Undo did not restore the original rows" }
            row.put("passed", true).put("undo_passed", true)
        } catch (e: Exception) { row.put("error", e.stackTraceToString()) }
        finally {
            vm.modelRequests.value[PromptMode.SORT]?.let { request ->
                row.put("system", request.system).put("input", request.input).put("answer", request.answer)
            }
            withContext(Dispatchers.Main) { models.clear() }
        }
        return row
    }

    private fun validate(case: JSONObject, answer: String) {
        val expected = case.getJSONObject("expected")
        when {
            expected.has("contains") -> {
                val words = expected.getJSONArray("contains")
                check((0 until words.length()).all { answer.contains(words.getString(it), true) }) { "Missing expected fact" }
            }
            expected.optBoolean("completion") -> check(answer.isNotBlank() && answer.split(Regex("\\s+")).size <= 12)
            expected.optBoolean("follow_up") -> check(answer.trim().split(Regex("\\s+")).size in 2..40 && '\n' !in answer.trim())
            else -> {
                val json = replyJson(answer)
                when {
                    expected.has("order") -> check((json as? JSONObject)?.optString("order") == expected.getString("order")) { "Incorrect order: $answer" }
                    expected.has("sections") -> check((json as? JSONObject)?.optJSONArray("sections")?.toString() == expected.getJSONArray("sections").toString()) { "Incorrect route assignments: $answer" }
                    expected.has("fields") -> {
                        val fields = expected.getJSONObject("fields")
                        val input = JSONObject(case.getString("input"))
                        if (case.getString("mode") == "SORT") {
                            val products = input.getJSONObject("products")
                            val preserved = input.getJSONObject("preserved_rows")
                            val rows = (products.keys().asSequence() + preserved.keys().asSequence()).sortedBy { it.substringAfter('_').toInt() }
                                .map { CheckItem(text = if (products.has(it)) products.getString(it) else preserved.getString(it)) }.toList()
                            val names = input.getJSONArray("store_sections")
                            val note = Note(checklist = true, items = rows)
                            val route = Note(checklist = true, items = (0 until names.length()).map { CheckItem(text = names.getString(it)) })
                            val sorting = ShoppingSort(note, route)
                            val wanted = sorting.parse(fields.toString())
                            val actual = sorting.parse(answer)
                            check(wanted.fields == actual.fields && wanted.details == actual.details) { "Incorrect product-to-section match: $answer" }
                            return
                        }
                        val supplied = input.optJSONObject("editable_fields")
                        val actual = if (supplied == null) json as? JSONObject else {
                            val fieldsMap = supplied.keys().asSequence().associateWith { supplied.getString(it) }
                            JSONObject(PageDocument(input.optString("page"), "", fieldsMap).parseEdit(answer))
                        }
                        if (actual?.opt("add_items") is String) actual.put("add_items", actual.getString("add_items").lines().filter { it.isNotBlank() }.joinToString("\n") { it.trim() })
                        check(actual != null && actual.length() == fields.length() && fields.keys().asSequence().all { key -> actual.opt(key)?.toString() == fields.get(key).toString() }) { "Unexpected edits: $answer" }
                    }
                    expected.has("tag") -> check(parseTags(answer, starterTags).contains(expected.getString("tag")))
                    expected.optBoolean("clarification") -> check(Experiment.CALCULATOR.parse(answer, "Split dinner equally").single().front.isEmpty())
                    expected.has("tool") -> {
                        val tool = Experiment.valueOf(expected.getString("tool"))
                        val findings = tool.parse(answer, expected.getString("source"))
                        check(findings.isNotEmpty())
                        if (tool == Experiment.CALCULATOR) check(Arithmetic(findings.single().front).evaluate() == "11")
                        if (tool == Experiment.RULES) check(findings.any { f ->
                            listOf("tie", "same", "both", "equal").any { f.front.contains(it, true) } &&
                                listOf("not specify", "does not", "doesn't", "unclear", "ambiguous", "missing", "leaves", "no tie").any { f.back.contains(it, true) }
                        }) { "Invented a tie ruling instead of identifying the gap" }
                    }
                }
            }
        }
    }
}
