package dev.kalle.aichat

import android.app.Instrumentation
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

internal fun Instrumentation.chatAttachmentChecks(context: Context, realModel: Boolean) = runBlocking {
    fun report(text: String) = sendStatus(0, Bundle().apply { putString("stream", "$text\n") })
    val fixtures = File(context.filesDir, "fixtures").apply { mkdirs() }
    val imageFile = File(fixtures, "red-square.png")
    val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply { drawColor(Color.WHITE); drawRect(96f, 96f, 416f, 416f, Paint().apply { color = Color.RED }) }
    imageFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
    val textFile = File(fixtures, "attachment-code.txt").apply { writeText("The secret attachment code is CEDAR-742.") }
    val pdfFile = File(fixtures, "square.pdf")
    val pdfDocument = PdfDocument()
    try {
        val pdf = pdfDocument
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(512, 512, 1).create())
        page.canvas.drawColor(Color.WHITE)
        page.canvas.drawRect(96f, 96f, 416f, 416f, Paint().apply { color = Color.RED })
        pdf.finishPage(page)
        pdfFile.outputStream().use { pdf.writeTo(it) }
    } finally { pdfDocument.close() }
    val attachmentStore = ChatAttachmentStore(context)
    val image = attachmentStore.import(Uri.fromFile(imageFile), true)
    val text = attachmentStore.import(Uri.fromFile(textFile), false)
    val pdf = attachmentStore.import(Uri.fromFile(pdfFile), true)
    check(image.images(context).single().isFile && pdf.images(context).single().isFile)
    check(text.content(context).contains("CEDAR-742"))
    check(runCatching { attachmentStore.import(Uri.fromFile(imageFile), false) }.isFailure)
    report("PASS text/image/PDF import, real private image bytes, text-only model rejection")
    val chatId = ChatStore(context).use { store ->
        val (chat, turn) = store.begin(null, "Read these files.", "Fixture", listOf(image, text, pdf))
        store.finish(turn, "Saved reply", "complete", "Fixture", null)
        chat
    }
    ChatStore(context).use { store ->
        check(store.turns(chatId).single().attachments == listOf(image, text, pdf))
    }
    report("PASS attachment history round-trip across database reopen")

    if (realModel) {
        val selected = requireNotNull(targetContext.getSharedPreferences("chat", 0).getString("uri", null))
        val model = withContext(Dispatchers.IO) { ModelFile.select(targetContext, Uri.parse(selected), persist = false) }
        check(model.vision) { "The selected LiteRT bundle does not provide a supported vision backend." }
        report("RUN selected phone model: ${model.name}, vision=${model.vision}")
        // Files live in the isolated store; Inference uses that same context and the phone's model URI grant.
        val inference = Inference(context)
        val system = "Answer directly in a few words. Read supplied images and files carefully."
        try {
            val first = inference.generate(model, emptyList(), "What shape and color are shown?", StopRequest(), {}, {},
                system = system, attachments = listOf(image))
            report("IMAGE REPLY: ${first.answer}")
            check(first.answer.contains("red", true) && first.answer.contains("square", true))
            val turn = Turn(1, "What shape and color are shown?", first.answer, "complete", model.name, null, listOf(image))
            val follow = inference.generate(model, listOf(turn), "What color was that shape?", StopRequest(), {}, {}, system = system)
            report("HISTORY REPLY: ${follow.answer}")
            check(follow.answer.contains("red", true))
            val file = inference.generate(model, emptyList(), "What is the secret attachment code?", StopRequest(), {}, {},
                system = system, attachments = listOf(text))
            report("FILE REPLY: ${file.answer}")
            check(file.answer.contains("CEDAR-742", true))
        } finally { inference.release() }
        report("PASS real LiteRT image understanding, image follow-up and file contents")
    }

    val fixtureModel = ModelFile(Uri.parse("file:///fixture.gguf"), "Gemma 4 E4B · LiteRT", true, vision = true)
    ModelLibrary(context, this).save(fixtureModel)
    context.getSharedPreferences("chat", 0).edit().putString("uri", fixtureModel.uri.toString()).putBoolean("gguf", true).commit()
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    val models = ViewModelStore()
    lateinit var vm: ChatViewModel
    withContext(Dispatchers.Main) { vm = ChatViewModel(app); models.put("fixture", vm) }
    withTimeout(10000) { vm.ui.first { !it.busy } }
    withContext(Dispatchers.Main) { vm.writeDraft("What can you tell me about these files?"); vm.attach(listOf(Uri.fromFile(imageFile), Uri.fromFile(textFile))) }
    withTimeout(10000) { vm.ui.first { !it.importingAttachments } }
    check(vm.ui.value.attachments.size == 2) { vm.ui.value.attachmentError.orEmpty() }
    val ids = vm.ui.value.attachments.map { it.id }
    withContext(Dispatchers.Main) { vm.open(chatId) }
    withTimeout(10000) { vm.ui.first { !it.busy && it.current == chatId } }
    withContext(Dispatchers.Main) { vm.open(null) }
    withTimeout(10000) { vm.ui.first { !it.busy && it.current == null } }
    check(vm.ui.value.attachments.map { it.id } == ids)
    report("PASS attachments and message draft survive chat navigation")
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    try {
        runOnMainSync { activity.setContent { CompositionLocalProvider(LocalContext provides context,
            LocalActivityResultRegistryOwner provides activity) {
            SirKnoteTheme { ChatScreen(vm, {}, {}, {}) }
        } } }
        waitForIdleSync()
        delay(700)
        fun capture(name: String) {
            uiAutomation.takeScreenshot().also { screenshot ->
                File(targetContext.cacheDir, "chat-attachments-$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot.recycle()
            }
        }
        fun find(node: android.view.accessibility.AccessibilityNodeInfo, label: String): android.view.accessibility.AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, label)?.let { found -> return found } }
            return null
        }
        suspend fun tap(label: String) {
            val node = withTimeout(5000) {
                while (true) {
                    uiAutomation.clearCache()
                    uiAutomation.rootInActiveWindow?.let { find(it, label) }?.let { return@withTimeout it }
                    delay(100)
                }
                @Suppress("UNREACHABLE_CODE") error(label)
            }
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            val time = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                android.view.MotionEvent.obtain(time, time + 50, action, bounds.exactCenterX(), bounds.exactCenterY(), 0).also {
                    sendPointerSync(it); it.recycle()
                }
            }
            waitForIdleSync(); delay(200)
        }
        capture("preview")
        var picker: Intent? = null
        val monitor = object : ActivityMonitor() {
            override fun onStartActivity(intent: Intent): ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT && intent.action != android.provider.MediaStore.ACTION_PICK_IMAGES) return null
                picker = intent
                return ActivityResult(android.app.Activity.RESULT_CANCELED, null)
            }
        }
        addMonitor(monitor)
        try {
            tap("Upload files"); capture("menu"); tap("Image")
            check(picker?.action == android.provider.MediaStore.ACTION_PICK_IMAGES && picker?.type == "image/*")
            picker = null
            tap("Upload files"); tap("File")
            check(picker?.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList() == listOf("*/*"))
        } finally { removeMonitor(monitor) }
        report("PASS the shared upload icon, unrestricted File picker and direct recent-photo Image picker")
        tap("Message"); capture("keyboard")
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        delay(300)
        withContext(Dispatchers.Main) { vm.removeAttachment(ids.first()) }
        check(vm.ui.value.attachments.single().id == ids.last())
        report("PASS local attachment removal; preview saved")
    } finally { runOnMainSync { models.clear(); activity.finish() } }
}
