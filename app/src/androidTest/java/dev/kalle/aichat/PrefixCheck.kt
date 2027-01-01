package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import java.io.File
import kotlinx.coroutines.runBlocking

/** Run only on a disposable emulator with synthetic fixtures from tools/tagging/emulator. */
internal fun prefixCheck(context: Context, name: String, phase: String) = runBlocking {
    val directory = context.cacheDir
    val model = ModelFile(Uri.fromFile(File(directory, name)), name, false, mtp = false)
    val inference = Inference(context)
    val report = StringBuilder("pid=${android.os.Process.myPid()} $phase $name\n")
    val folder = context.prefixFolder(model)
    try {
        if (phase == "ui") {
            check(context.getSharedPreferences("chat", 0).edit().putString("uri", model.uri.toString())
                .putString("name", name).putBoolean("gguf", false).commit())
            return@runBlocking "PASS"
        }
        if (phase == "write" || phase == "standard") {
            inference.setPrefix(model, false, StopRequest())
            check(!folder.exists())
            if (phase == "write") inference.setPrefix(model, true, StopRequest())
        } else check(model.prefixId in inference.prefixModels.value)
        if (phase == "references") {
            val target = File(folder, "TAGS")
            val templates = PromptTemplate.entries.associateWith { it.system }
            val note = Note(checklist = false, body = "Bake sourdough bread on Saturday")
            val input = tagPrompt(note)
            var digest: ByteArray? = null
            var firstCount = 0
            for (nameOfProject in listOf("River", "Valley")) {
                val reference = Note(id = "job", checklist = false, alwaysContext = true, body = "I develop $nameOfProject ERP.")
                val (system, end) = prepareSystemPrompt(PromptMode.TAGS, templates, listOf(reference, note))
                check(system.indexOf(nameOfProject) >= end && system.take(end).contains(tagCatalog(starterTags)))
                val result = inference.generate(model, emptyList(), input, StopRequest(), {}, {}, PromptMode.TAGS,
                    system, promptEnd = end)
                check(inference.liteRuntimeInfo() == null && !result.limited)
                val count = checkNotNull(result.metrics.inputTokens)
                inference.release()
                val bytes = target.readBytes().prefixDigest()
                if (digest == null) {
                    digest = bytes
                    firstCount = count
                } else check(digest.contentEquals(bytes) && count < firstCount)
                report.appendLine("$nameOfProject tokens=$count output=${result.metrics.outputTokens} cache=${target.length()}")
            }
            return@runBlocking report.append("PASS").toString()
        }
        for ((key, mode) in listOf("sort" to PromptMode.SORT, "tag" to PromptMode.TAGS)) {
            fun data(part: String) = File(directory, "$key.$part").readText()
            val system = data("prefix").substringAfter("system\n").substringBefore("<turn|>")
            val target = File(folder, mode.name)
            val requests = if (phase == "write") listOf("A", "B", "A") else listOf("A")
            for ((index, letter) in requests.withIndex()) {
                val input = data(letter).substringBefore("<turn|>")
                val result = inference.generate(model, emptyList(), input, StopRequest(), {}, {}, mode, system)
                val entry = "$key.$letter ${result.metrics.inputTokens} tokens ${result.metrics.totalMs}ms ${result.answer.take(60)}"
                report.appendLine(entry)
                android.util.Log.i("PrefixCheck", entry)
                if (phase == "standard") {
                    check(!target.exists() && inference.liteRuntimeInfo() != null)
                    continue
                }
                check(inference.liteRuntimeInfo() == null)
                if (phase == "write") check(!target.exists()) else check(target.length() > 64)
                val expected = File(directory, "${model.prefixId}.$key.$letter.answer")
                val count = data("$letter.ids").trim().split(" ").size
                if (phase == "write" && index == 0) {
                    check(result.metrics.inputTokens == count + data("prefix.ids").trim().split(" ").size)
                    expected.writeText(result.answer)
                } else {
                    check(result.metrics.inputTokens == count)
                    if (letter == "A") check(result.answer == expected.readText())
                }
            }
        }
        if (phase == "write") {
            inference.release()
            check(listOf("SORT", "TAGS").all { File(folder, it).length() > 64 })
        }
        report.append("PASS")
        report.toString()
    } finally { inference.release() }
}
