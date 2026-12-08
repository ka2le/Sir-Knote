package dev.kalle.aichat

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

internal fun fileNotesChecks(context: Context, check: (String,Boolean) -> Unit) = runBlocking {
    val fixtures = File(context.cacheDir,"files-fixture").apply { mkdirs() }
    val image = File(fixtures,"photo.png")
    val bitmap = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }
    image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
    val binary = File(fixtures,"drawing.bin").apply { writeBytes(byteArrayOf(0,1,2,127,-1,42)) }
    val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main)
    val controller = NotesController(context,scope,Inference(context))
    try {
        withTimeout(6000) { controller.ui.first { it.ready } }
        val note = Note(checklist=false,title="Inline file checks",body="before after")
        NoteStore(context).use { it.write(listOf(NoteChange(note.id,note)),emptyList()) }
        // A fresh controller reloads the actual stored fixture, matching ordinary app startup.
    } finally { withContext(Dispatchers.Main) { controller.close() }; scope.cancel() }
    val work = CoroutineScope(SupervisorJob()+Dispatchers.Main)
    val editor = NotesController(context,work,Inference(context))
    try {
        withTimeout(6000) { editor.ui.first { it.ready && it.notes.any { n -> n.title == "Inline file checks" } } }
        val note = editor.ui.value.notes.single { it.title == "Inline file checks" }
        withContext(Dispatchers.Main) {
            editor.open(note.id)
            editor.attachFiles(note.id,listOf(Uri.fromFile(image),Uri.fromFile(binary)),FileInsertion("body",7))
        }
        withTimeout(6000) { editor.ui.first { it.openNote?.files?.size == 2 && note.id !in it.importing } }
        val imported = editor.ui.value.openNote!!
        check("Images and arbitrary binary files retain their names and insertion point", imported.files.map { it.name } == listOf("photo.png","drawing.bin") && imported.files.all { it.offset == 7 })
        check("Private copies preserve the exact binary bytes", editor.noteFile(imported.files[1]).readBytes().contentEquals(binary.readBytes()))
        check("Image metadata enables an inline thumbnail", imported.files.first().image)
        withContext(Dispatchers.Main) { editor.edit(note.id) { it.copy(body="new before after") } }
        check("Typing before files carries their occurrences with the text", editor.ui.value.openNote!!.files.all { it.offset == 11 })
        withContext(Dispatchers.Main) { editor.undo() }
        check("Undo restores file positions and imported bytes", editor.ui.value.openNote!!.files == imported.files && editor.noteFile(imported.files.first()).isFile)
        val file = imported.files.first()
        withContext(Dispatchers.Main) { editor.undoable(note.id,"File removed") { it.copy(files=it.files.filterNot { f -> f.id==file.id }) }; editor.undo() }
        check("Removing an attachment is locally undoable", editor.ui.value.openNote!!.files == imported.files)
        val versions = editor.versions(note.id)
        check("History retains the files for later restoration", versions.any { it.note.files.isNotEmpty() } && imported.files.all { editor.noteFile(it).isFile })
        val list = Note(checklist=true,title="Attachment-only list")
        NoteStore(context).use { it.write(listOf(NoteChange(list.id,list)),emptyList()) }
    } finally { withContext(Dispatchers.Main) { editor.close() }; work.cancel() }
}

internal fun receivedPodcastClipChecks(context: Context, check: (String,Boolean)->Unit) {
    val notes = NoteStore(context).use { it.load().first }
    val target = notes.filter { it.title == "Audio clip integration" }.maxByOrNull { it.updated }
    check("Sir Knote owns the podcast's received audio file", target != null && target.files.isNotEmpty() && target.files.all { it.audio })
    val file = target!!.files.first()
    val local = NoteFileStore(context).file(file)
    val metadata = MediaMetadataRetriever()
    val duration = try { metadata.setDataSource(local.absolutePath); metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() }
        finally { metadata.release() }
    check("The received clip is a playable independent 70-second M4A", file.name.endsWith(".m4a") && kotlin.math.abs(duration-70_000)<180)
    val repository = ReadingNotesRepository.get(context)
    val row = target.items.first { file.field == "item:${it.id}" }
    val deleted = repository.edit(target,target.copy(items=target.items.filterNot { it.id==row.id }))!!
    val restored = repository.edit(deleted,deleted.copy(items=deleted.items+row))!!
    check("Undoing a podcast row deletion restores its sound file", restored.files.any { it.id==file.id } && local.isFile)
    val removedFile = repository.edit(restored,restored.copy(files=restored.files.filterNot { it.id==file.id }))!!
    val removedRow = repository.edit(removedFile,removedFile.copy(items=removedFile.items.filterNot { it.id==row.id }))!!
    val restoredRow = repository.edit(removedRow,removedRow.copy(items=removedRow.items+row))!!
    check("Row Undo does not resurrect a file explicitly removed earlier", restoredRow.files.none { it.id==file.id })
    // Restore the file for the ordinary rendered file actions check.
    repository.edit(restoredRow,restoredRow.copy(files=restoredRow.files+file))
}

internal fun seedFileUiFixtures(context: Context): String {
    fun publish(name: String, mime: String, bytes: ByteArray) {
        val collection=if(mime.startsWith("image/")) android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val folder=if(mime.startsWith("image/")) "Pictures/SirKnoteChecks/" else "Download/SirKnoteChecks/"
        context.contentResolver.delete(collection,"${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${android.provider.MediaStore.MediaColumns.RELATIVE_PATH}=?",arrayOf(name,folder))
        val values=android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE,mime)
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,folder)
            put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
        }
        val uri=requireNotNull(context.contentResolver.insert(collection,values))
        requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(bytes) }
        context.contentResolver.update(uri,android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING,0) },null,null)
    }
    val bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(80,160,110)) }
    val png=java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray(); bitmap.recycle()
    publish("fixture-photo.png","image/png",png)
    val document=android.graphics.pdf.PdfDocument()
    val page=document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200,200,1).create())
    page.canvas.drawText("Attachment fixture",15f,30f,android.graphics.Paint().apply { textSize=16f })
    document.finishPage(page)
    val pdf=java.io.ByteArrayOutputStream().also { document.writeTo(it) }.toByteArray(); document.close()
    publish("fixture-document.pdf","application/pdf",pdf)
    val note=Note(checklist=false,title="Files at the cursor",body="Before upload after upload")
    NoteStore(context).use { it.write(listOf(NoteChange(note.id,note)),emptyList()) }
    File(context.filesDir,"file-ui-fixture.json").writeText(org.json.JSONObject().put("note",note.id).toString())
    return note.id
}

internal fun verifyFileUi(context: Context, check:(String,Boolean)->Unit) {
    val id=org.json.JSONObject(File(context.filesDir,"file-ui-fixture.json").readText()).getString("note")
    val note=NoteStore(context).use { it.load().first.single { n->n.id==id } }
    File(context.filesDir,"file-ui-result.json").writeText(note.encode())
    check("The real upload picker inserts an image at the selected cursor",note.files.any { it.image && it.offset==7 && it.field=="body" })
    val photo=NoteFileStore(context).file(note.files.first { it.image })
    val bitmap=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(photo))
    check("The photo original decodes for a real inline thumbnail",bitmap.width>0 && bitmap.height>0)
    bitmap.recycle()
    val document=note.files.single { it.mime=="application/pdf" }
    check("A second file keeps its filename and its own position",document.name=="fixture-document.pdf" && document.offset==note.body.length)
    val clipboard=context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
    val uri=clipboard?.getItemAt(0)?.uri
    check("Copy puts the actual file on the clipboard",uri?.authority=="dev.kalle.aichat.files")
    val copied=requireNotNull(context.contentResolver.openInputStream(uri!!)).use { it.readBytes() }
    check("The copied file URI grants readable original bytes",copied.contentEquals(NoteFileStore(context).file(document).readBytes()))
    val name=context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)!!.use { it.moveToFirst();it.getString(0) }
    check("Copied files retain name.extension outside the app",name==document.name)
    File(context.filesDir,"file-ui-result.json").writeText(note.encode())
}
