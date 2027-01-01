package dev.kalle.aichat

import android.app.ActivityManager
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import com.google.ai.edge.litertlm.BackendType
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

// Explicit device benchmark. Fixtures live in the target cache, never in the APK or notes.
internal fun Instrumentation.basketBenchmark(filename: String, selectAfter: Boolean) = runBlocking(Dispatchers.IO) {
    require(filename.endsWith(".litertlm") && '/' !in filename && '\\' !in filename)
    val app = targetContext
    val library = ModelLibrary(app, this)
    val folder = checkNotNull(library.state.value.folder)
    val uri = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder) + "/" + filename)
    val prefs = app.getSharedPreferences("chat", Context.MODE_PRIVATE)
    val previous = prefs.getString("uri", null)
    val cases = JSONArray(File(app.cacheDir, "basket-input.json").readText())
    val report = File(app.cacheDir, "basket-output.jsonl")
    val am = app.getSystemService(ActivityManager::class.java)
    val power = app.getSystemService(PowerManager::class.java)
    fun snapshot(): JSONObject {
        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val state = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val row = JSONObject().put("pssKiB", memory.totalPss).put("graphicsKiB", memory.getMemoryStat("summary.graphics"))
            .put("availableKiB", state.availMem / 1024).put("lowMemory", state.lowMemory)
        if (android.os.Build.VERSION.SDK_INT >= 29) row.put("thermal", power.currentThermalStatus)
        File("/proc/self/status").forEachLine { line ->
            if (line.startsWith("VmRSS:") || line.startsWith("VmHWM:") || line.startsWith("VmSwap:"))
                row.put(line.substringBefore(':'), line.substringAfter(':').trim().substringBefore(' ').toLong())
        }
        return row
    }
    val model = ModelFile.select(app, uri, persist = false)
    check(model.name == filename)
    if (filename.endsWith("-cpu.litertlm")) {
        ModelAccess.open(app, model, StopRequest(), {}).use { access ->
            ModelInfo.from(access.file.absolutePath).use { info ->
                check(info is ModelInfo.Llm)
                val backends = info.supportedBackends(Modality.TEXT)
                check(BackendType.CPU in backends && BackendType.GPU !in backends) {
                    "Expected CPU-only model, got $backends"
                }
            }
        }
    }
    val engine = Inference(app)
    val start = JSONObject().put("file", filename).put("before", snapshot())
    report.writeText("$start\n")
    var valid = 0
    try {
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val compact = case.optBoolean("compact")
            val count = if (compact) case.getString("user").lines().size
                else JSONObject(case.getString("user")).getJSONObject("products").length()
            val stop = StopRequest()
            val row = JSONObject().put("case", case.getString("group")).put("count", count)
            var ready = 0L
            val t = SystemClock.elapsedRealtime()
            val result = try {
                engine.generate(model, emptyList(), case.getString("user"), stop,
                    { if (it == "Preparing reply…") ready = SystemClock.elapsedRealtime() - t },
                    {}, PromptMode.SORT, case.getString("system"))
            } finally { stop.stop() }
            val ms = SystemClock.elapsedRealtime() - t
            val runtime = checkNotNull(engine.liteRuntimeInfo())
            val accepted = runCatching {
                check(!result.limited)
                if (compact) {
                    val text = result.answer.trim()
                    check(text.matches(Regex("[1-9][0-9]*(,[1-9][0-9]*)*")))
                    val actual = text.split(',').map(String::toInt)
                    check(actual.sorted() == (1..count).toList())
                    val expected = case.getString("assistant").split(',').map(String::toInt)
                    actual.indices.count { actual[it] == expected[it] }
                } else scoreLabels(case, result.answer)
            }
            if (accepted.isSuccess) valid++
            row.put("ms", ms).put("loadMs", ready).put("metrics", JSONObject(result.metrics.encode()))
                .put("backend", runtime.first).put("mtp", runtime.second).put("memory", snapshot())
                .put("accepted", accepted.isSuccess).put("hits", accepted.getOrDefault(0))
                .put("reply", result.answer)
            report.appendText("$row\n")
            sendStatus(1, Bundle().apply { putString("stream", "\nCase ${i+1}: $ms ms, ${runtime.first}, accepted=${accepted.isSuccess}\n") })
        }
    } finally { engine.release() }
    if (selectAfter) {
        check(valid > 0 && prefs.getString("uri", null) == previous)
        val saved = library.import(uri)
        check(prefs.edit().putString("uri", saved.uri.toString()).putString("name", saved.name)
            .putBoolean("gguf", false).putBoolean("codex", false).commit())
    }
    "Completed ${cases.length()} cases, $valid accepted, selected=$selectAfter"
}

private fun scoreLabels(case: JSONObject, answer: String): Int {
    val request = JSONObject(case.getString("user"))
    val products = request.getJSONObject("products")
    val sections = request.getJSONArray("store_sections")
    ShoppingSort(
        Note(checklist = true, items = List(products.length()) { CheckItem(text = products.getString("item_${it+1}")) }),
        Note(checklist = true, items = List(sections.length()) { CheckItem(text = sections.getString(it)) })
    ).parse(answer)
    val expected = JSONObject(case.getString("assistant"))
    val reply = replyJson(answer) as JSONObject
    check(reply.length() == expected.length())
    return expected.keys().asSequence().count { reply.getString(it) == expected.getString(it) }
}
