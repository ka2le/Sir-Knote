package dev.kalle.aichat

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.security.MessageDigest

internal fun modelTransferChecks(context: Context, tree: Uri) = runBlocking {
    val test = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("model-transfer-check-$name", mode)
    }
    val prefs = test.getSharedPreferences("chat", 0)
    prefs.edit().clear().commit()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val data = "GGUFtiny-transfer-fixture".toByteArray()
    var payload = data
    var requests = 0
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        requests++
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(payload.toResponseBody()).build()
    }.build()
    val library = ModelLibrary(test, scope, client)
    val expected = modelCatalog.first().copy(id = "transfer-test", filename = "sirknote-transfer-check.gguf", size = data.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) })
    suspend fun settled() = withTimeout(10000) { library.state.first { !it.busy } }
    var document: Uri? = null
    try {
        library.chooseFolder(tree)
        check(settled().error == null)
        library.download(expected)
        val complete = settled()
        check(complete.error == null) { complete.error.orEmpty() }
        document = complete.files.single { it.name == expected.filename }.uri
        checkNotNull(context.contentResolver.openInputStream(document)).use { check(it.readBytes().contentEquals(data)) }
        check(requests == 1)
        library.save(complete.files.single { it.name == expected.filename }.copy(draftTokens = 7, mtp = false))
        library.refresh()
        check(settled().files.single { it.name == expected.filename }.draftTokens == 7)
        library.download(expected)
        val adopted = settled()
        check(adopted.error == null)
        check(adopted.files.single { it.name == expected.filename }.draftTokens == 7)
        check(!adopted.files.single { it.name == expected.filename }.mtp)
        check(requests == 1) { "An existing verified model was downloaded twice" }
        payload = data.copyOf().apply { this[0] = 0 }
        library.download(expected.copy(filename = "sirknote-corrupt-check.gguf"))
        val corrupt = settled()
        check(corrupt.error?.contains("checksum") == true)
        check(corrupt.files.none { it.name == "sirknote-corrupt-check.gguf" })
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, android.provider.DocumentsContract.getDocumentId(parent))
        context.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { rows ->
            while (rows.moveToNext()) check(!rows.getString(0).startsWith(".sirknote-")) { "Failed transfer left a partial document" }
        }
        check(prefs.getStringSet("modelPartials", emptySet()).orEmpty().isEmpty())
    } finally {
        document?.let { android.provider.DocumentsContract.deleteDocument(context.contentResolver, it) }
        scope.cancel()
        prefs.edit().clear().commit()
    }
}

internal fun scopedModelChecks(context: Context, uri: Uri) {
    val model = ModelFile.select(context, uri, persist = false)
    check(model.gguf)
    val access = ModelAccess.open(context, model, StopRequest(), {})
    try {
        check(android.system.OsConstants.S_ISLNK(android.system.Os.lstat(access.file.path).st_mode)) { "Shared weights were copied into private cache" }
        NativeModelFiles.prepare("libaichat.so")
        val before = NativeModelFiles.readOpens()
        val handle = GgufNative.open(access.file.path.encodeToByteArray(), 2, 512)
        try {
            GgufNative.generate(handle, arrayOf("Be brief".encodeToByteArray(), "A small story".encodeToByteArray()),
                8, true, GgufStream(StopRequest(), {}))
        } finally { GgufNative.close(handle) }
        check(NativeModelFiles.readOpens() > before) { "The runtime bypassed scoped descriptor access" }
        val one = NativeModelFiles.openForNative(access.file.path)
        val two = NativeModelFiles.openForNative(access.file.path)
        check(one >= 0 && two >= 0 && one != two)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.adoptFd(one)).use { first ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.adoptFd(two)).use { second ->
                check(first.read() == 'G'.code && first.read() == 'G'.code)
                check(second.read() == 'G'.code && second.read() == 'G'.code) { "Native model reads shared seek offsets" }
            }
        }
    } finally { access.close() }
    check(NativeModelFiles.openForNative(access.file.path) == -2)
}

internal fun modelLibraryChecks(context: Context) {
    val test = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("model-library-check-$name", mode)
    }
    val prefs = test.getSharedPreferences("chat", 0)
    prefs.edit().clear().commit()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
        prefs.edit().putString("uri", "content://models/old").putString("name", "existing.gguf").putBoolean("gguf", true).commit()
        val library = ModelLibrary(test, scope)
        check(library.state.value.models.single().name == "existing.gguf")
        val q8 = ModelFile(Uri.parse("content://models/q8"), modelCatalog.single { it.id == "e4b-q8" }.filename, true)
        val qat = ModelFile(Uri.parse("content://models/qat"), modelCatalog.single { it.id == "e4b-qat" }.filename, true)
        val draft = ModelFile(Uri.parse("content://models/draft"), modelCatalog.single { it.id == "e4b-q8-mtp" }.filename, true)
        library.save(q8)
        check(q8.draftTokens == 3)
        library.save(qat)
        library.save(draft)
        check(library.state.value.models.size == 3)
        check(library.state.value.models.single { it.uri == q8.uri }.draftUri == draft.uri)
        check(library.state.value.models.single { it.uri == qat.uri }.draftUri == null)
        library.save(library.state.value.models.single { it.uri == q8.uri }.copy(mtp = false, draftTokens = 7))
        library.save(qat.copy(mtp = true, draftTokens = 2))
        val restored = ModelLibrary(test, scope).state.value
        check(restored.models.size == 3)
        check(!restored.models.single { it.uri == q8.uri }.mtp)
        check(restored.models.single { it.uri == q8.uri }.draftUri == draft.uri)
        check(restored.models.single { it.uri == q8.uri }.draftTokens == 7)
        check(restored.models.single { it.uri == qat.uri }.draftTokens == 2)
        check(restored.models.single { it.uri == qat.uri }.mtp)
        library.save(q8.copy(mtp = false))
        check(library.state.value.models.size == 3)
        check(library.state.value.models.single { it.uri == q8.uri }.draftUri == draft.uri)
    } finally {
        scope.cancel()
        prefs.edit().clear().commit()
    }
}
