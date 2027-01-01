package dev.kalle.aichat

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Exercise the real persisted SAF URI. No writes to user notes or model selection. */
internal fun checkModelPackage(context: Context, option: String) = runBlocking(Dispatchers.IO) {
    val size = option.removePrefix("disk-")
    require(size == "E2B" || size == "E4B")
    val name = "notes-assistant-gemma-4-$size-v2-package.litertlm"
    val saved = ModelLibrary(context, this).state.value.models.single { it.name == name }
    val model = ModelFile.select(context, saved.uri, persist = false)
    val stop = StopRequest()
    val legacy = ModelAccess.open(context, model, stop, {}).use { access ->
        val old = runCatching { access.file.inputStream().use { it.read() } }.exceptionOrNull()
        access.readAt { check(it.read() == 'L'.code) }
        access.readAt(specialistPackage(name)!!.graphBytes + 4) {
            val header = ByteArray(4)
            java.io.DataInputStream(it).readFully(header)
            check(header.decodeToString() == "TFL3")
        }
        old?.javaClass?.simpleName ?: "readable"
    }
    val route = Note(checklist = true, items = listOf("Fruit", "Dairy", "Bakery").map { CheckItem(text = it) })
    val list = Note(checklist = true, items = listOf("Milk", "Bread", "Apples").map { CheckItem(text = it) })
    val sort = ShoppingSort(list, route, true)
    if (option.startsWith("disk-")) {
        val root = File(context.cacheDir, "package-check-" + newId())
        check(root.mkdir())
        val isolated = object : ContextWrapper(context) { override fun getCacheDir() = root }
        try {
            val system = sort.orderSystem()
            val cold = DiskGemma.open(isolated, model, stop)
            val snapshot = File(isolated.prefixFolder(model), "SORT")
            try {
                cold.warm(PromptMode.SORT, system, stop)
                check(cold.lastSource == "built" && !snapshot.exists())
                cold.warm(PromptMode.SORT, system, stop)
                check(cold.lastSource == "RAM" && !snapshot.exists())
            } finally { cold.close() }
            check(snapshot.length() > 64)
            val disk = DiskGemma.open(isolated, model, stop)
            try {
                var answer = ""
                disk.runPrefix(sort.prompt(""), PromptMode.SORT, system, system.length, stop) { answer = it }
                sort.parse(answer)
                check(disk.lastSource == "disk" && disk.lastRounds > 0)
                val savedDisk = model.prefixId in context.getSharedPreferences("chat", 0).getStringSet("prefixModels", null).orEmpty()
                return@runBlocking "PASS $option sort=$answer source=${disk.lastSource} rounds=${disk.lastRounds} accepted=${disk.lastAccepted}" +
                    " savedMtp=${saved.mtp} savedDisk=$savedDisk deferredWrite=true"
            } finally { disk.close() }
        } finally { root.deleteRecursively() }
    }
    // A real disk preference must not silently route the regular-engine check back to DiskGemma.
    val testPrefs = "package-check-" + newId()
    val isolated = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int) =
            context.getSharedPreferences(if (name == "chat") testPrefs else name, mode)
    }
    val engine = Inference(isolated)
    try {
        val result = engine.generate(model, emptyList(), sort.prompt(""), stop, {}, {}, PromptMode.SORT, sort.orderSystem())
        check(!result.limited)
        sort.parse(result.answer)
        val runtime = checkNotNull(engine.liteRuntimeInfo())
        check(runtime.second)
        "PASS $size oldLink=$legacy sort=${result.answer} runtime=$runtime"
    } finally {
        engine.release()
        context.deleteSharedPreferences(testPrefs)
    }
}
