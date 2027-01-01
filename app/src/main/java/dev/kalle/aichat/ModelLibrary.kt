package dev.kalle.aichat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class ModelLibraryState(
    val files: List<ModelFile> = emptyList(), val folder: Uri? = null, val folderName: String = "Choose download folder",
    val busy: Boolean = false, val downloading: String? = null, val bytes: Long = 0, val total: Long = 0,
    val error: String? = null, val status: String = "",
) {
    val models get() = files.filterNot { isModelCompanion(it.name) }
}

/** Scoped folder access, durable references and direct verified downloads. No private weight copies. */
internal class ModelLibrary(private val context: Context, private val scope: CoroutineScope,
    private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()) {
    private val prefs = context.getSharedPreferences("chat", 0)
    private val resolver = context.contentResolver
    private val mutable = MutableStateFlow(ModelLibraryState(files = restore(),
        folder = prefs.getString("modelFolder", null)?.let(Uri::parse),
        folderName = prefs.getString("modelFolderName", null) ?: "Choose download folder"))
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var call: okhttp3.Call? = null

    private fun restore(): List<ModelFile> {
        val saved = runCatching {
            val array = JSONArray(prefs.getString("modelLibrary", "[]"))
            List(array.length()) { i ->
                val item = array.getJSONObject(i)
                ModelFile(Uri.parse(item.getString("uri")), item.getString("name"), item.getBoolean("gguf"),
                    item.optBoolean("mtp", true), item.optString("draftUri").takeIf(String::isNotBlank)?.let(Uri::parse),
                    item.optString("draftName").takeIf(String::isNotBlank),
                    if (item.isNull("bundledMtp")) null else item.getBoolean("bundledMtp"),
                    savedMtpDraftTokens(item.optInt("draftTokens", DEFAULT_MTP_DRAFT_TOKENS)), item.optBoolean("vision"))
            }
        }.getOrDefault(emptyList())
        val legacy = prefs.getString("uri", null)?.let { uri ->
            ModelFile(Uri.parse(uri), prefs.getString("name", "Local model") ?: "Local model", prefs.getBoolean("gguf", false))
        }
        return if (legacy != null && saved.none { it.uri == legacy.uri }) saved + legacy else saved
    }

    @Synchronized fun save(model: ModelFile) {
        require(model.draftTokens in MIN_MTP_DRAFT_TOKENS..MAX_MTP_DRAFT_TOKENS) { "Choose 1–16 draft tokens." }
        val files = (mutable.value.files.filterNot { it.uri == model.uri } + model).sortedBy { it.name.lowercase() }
        persistFiles(files)
    }

    private fun persistFiles(files: List<ModelFile>) {
        val paired = files.map { main ->
            val companionName = modelCatalog.find { it.filename == main.name }?.companion?.let { id -> modelCatalog.find { it.id == id }?.filename }
            val companion = files.find { it.name == companionName }
            if (companion == null) main else main.copy(draftUri = companion.uri, draftName = companion.name)
        }
        val array = JSONArray()
        paired.forEach { file -> array.put(JSONObject().put("uri", file.uri.toString()).put("name", file.name).put("gguf", file.gguf)
            .put("mtp", file.mtp).put("bundledMtp", file.bundledMtp).put("draftTokens", file.draftTokens).put("vision", file.vision)
            .put("draftUri", file.draftUri?.toString().orEmpty()).put("draftName", file.draftName.orEmpty())) }
        check(prefs.edit().putString("modelLibrary", array.toString()).commit()) { "Cannot save model library." }
        mutable.update { it.copy(files = paired) }
    }

    suspend fun import(uri: Uri): ModelFile = withContext(Dispatchers.IO) {
        val model = ModelFile.select(context, uri)
        require(!isModelCompanion(model.name)) { "Choose the main model. Its MTP companion is paired from the model folder." }
        val old = mutable.value.files.find { it.uri == uri }
        save(model.copy(mtp = old?.mtp ?: true, draftUri = old?.draftUri, draftName = old?.draftName,
            draftTokens = old?.draftTokens ?: DEFAULT_MTP_DRAFT_TOKENS))
        mutable.value.files.first { it.uri == uri }
    }

    private fun children(directory: Uri): List<Pair<String, Uri>> {
        val query = Docs.buildChildDocumentsUriUsingTree(directory, Docs.getDocumentId(directory))
        return resolver.query(query, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME, Docs.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0) to Docs.buildDocumentUriUsingTree(directory, rows.getString(1))) }
        } ?: error("Cannot read the model folder. Choose it again.")
    }
    private fun root(tree: Uri) = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))

    // A package can be copied into an already granted folder while the app is closed.
    // Only reconcile files in the direct, readable directory. Leave other grants alone.
    suspend fun discoverPackages(): Set<Uri> = withContext(Dispatchers.IO) {
        val folder = mutable.value.folder ?: return@withContext emptySet()
        val entries = try { children(root(folder)) } catch (_: Exception) { return@withContext emptySet() }
        val packages = entries.filter { specialistPackage(it.first) != null }
        if (packages.isEmpty()) return@withContext emptySet()
        for ((name, uri) in packages) {
            if (mutable.value.files.any { it.uri == uri }) continue
            try {
                val expected = checkNotNull(specialistPackage(name))
                if (resolver.openFileDescriptor(uri, "r")?.use { it.statSize } == expected.size) {
                    save(ModelFile.select(context, uri, persist = false))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* An incomplete copy can be scanned again. */ }
        }
        val dir = Docs.getTreeDocumentId(folder).trimEnd('/')
        val ids = entries.mapTo(hashSetOf()) { Docs.getDocumentId(it.second) }
        synchronized(this@ModelLibrary) {
            val files = mutable.value.files
            val missing = files.filter { file ->
                if (!file.name.startsWith("willys-", true) && specialistPackage(file.name) == null) false
                else if (file.uri.authority != folder.authority || !Docs.isDocumentUri(context, file.uri)) false
                else {
                    val id = Docs.getDocumentId(file.uri)
                    id.substringBeforeLast('/', "") == dir && id !in ids
                }
            }.mapTo(hashSetOf()) { it.uri }
            if (missing.isNotEmpty()) persistFiles(files.filterNot { it.uri in missing })
            missing
        }
    }

    fun chooseFolder(tree: Uri) = launch {
        require(tree.authority == "com.android.externalstorage.documents") { "Choose a local folder in internal storage or on an SD card." }
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        children(root(tree))
        val name = Docs.getTreeDocumentId(tree).substringAfter(':').ifBlank { "Internal storage" }
        check(prefs.edit().putString("modelFolder", tree.toString()).putString("modelFolderName", name).commit()) { "Cannot save model folder." }
        mutable.update { it.copy(folder = tree, folderName = name) }
        scanFolder(tree)
    }

    fun refresh() = launch { scanFolder(checkNotNull(mutable.value.folder) { "Choose a model folder first." }) }

    private suspend fun scanFolder(tree: Uri) {
        // Only app-created incomplete documents are eligible for cleanup after interruption.
        val pending = prefs.getStringSet("modelPartials", emptySet()).orEmpty().toSet()
        pending.forEach { item -> if (runCatching { Docs.deleteDocument(resolver, Uri.parse(item)) }.getOrDefault(false)) pending(item, false) }
        var found = 0
        // Match Lego's shared subfolders as well as a flat Downloads/Models folder.
        suspend fun scan(directory: Uri, depth: Int) {
            children(directory).forEach { (name, uri) ->
                currentCoroutineContext().ensureActive()
                if (name.endsWith(".litertlm", true) || name.endsWith(".gguf", true)) {
                    if (!name.contains("mmproj", true)) {
                        val old = mutable.value.files.find { it.uri == uri }
                        val file = ModelFile.select(context, uri, persist = false)
                        save(file.copy(mtp = old?.mtp ?: true, draftUri = old?.draftUri, draftName = old?.draftName,
                            draftTokens = old?.draftTokens ?: DEFAULT_MTP_DRAFT_TOKENS))
                        found++
                    }
                } else if (depth < 2) {
                    val type = resolver.getType(uri)
                    if (type == Docs.Document.MIME_TYPE_DIR) scan(uri, depth + 1)
                }
            }
        }
        scan(root(tree), 0)
        mutable.update { it.copy(status = "$found model files found") }
    }

    private fun pending(uri: String, add: Boolean) {
        val values = prefs.getStringSet("modelPartials", emptySet()).orEmpty().toMutableSet()
        if (add) values.add(uri) else values.remove(uri)
        check(prefs.edit().putStringSet("modelPartials", values).commit()) { "Cannot save download state." }
    }

    private fun adoptDownload(uri: Uri) {
        val file = ModelFile.select(context, uri, persist = false)
        val previous = mutable.value.files.find { it.uri == uri }
        save(file.copy(mtp = previous?.mtp ?: true, draftTokens = previous?.draftTokens ?: DEFAULT_MTP_DRAFT_TOKENS,
            draftUri = previous?.draftUri, draftName = previous?.draftName))
    }

    fun download(expected: ModelDownload) = launch {
        val tree = checkNotNull(mutable.value.folder) { "Choose a model folder first." }
        mutable.update { it.copy(downloading = expected.id, total = expected.size, bytes = 0, status = "Keep the app open while downloading") }
        // An existing complete file can be adopted without a second copy or network transfer.
        val existing = children(root(tree)).find { it.first == expected.filename }?.second
        if (existing != null) {
            checkNotNull(resolver.openInputStream(existing)).use { input ->
                copyModelDownload(input, object : java.io.OutputStream() { override fun write(b: Int) {} ; override fun write(b: ByteArray, off: Int, len: Int) {} }, expected,
                    { ensureActive() }, { n -> mutable.update { it.copy(bytes = n) } })
            }
            adoptDownload(existing)
            mutable.update { it.copy(status = "Added ${expected.filename}") }
            return@launch
        }
        var document = checkNotNull(Docs.createDocument(resolver, root(tree), "application/octet-stream", ".sirknote-${UUID.randomUUID()}.partial"))
        var complete = false
        pending(document.toString(), true)
        try {
            val request = client.newCall(Request.Builder().url(expected.url).build()).also { call = it }
            request.execute().use { response ->
                check(response.isSuccessful) { "Download HTTP ${response.code}. Open Source to check model access, then retry." }
                val body = checkNotNull(response.body) { "Empty download response." }
                check(body.contentLength() < 0 || body.contentLength() == expected.size) { "Unexpected model size. Open Source to check the download." }
                body.byteStream().use { input ->
                    checkNotNull(resolver.openOutputStream(document, "w")).use { output ->
                        var last = 0L
                        copyModelDownload(input, output, expected, { ensureActive() }) { n ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 200 || n == expected.size) { mutable.update { it.copy(bytes = n) }; last = now }
                        }
                    }
                }
            }
            ensureActive()
            // Check what the provider stored before exposing a loadable filename.
            mutable.update { it.copy(status = "Verifying saved model…") }
            checkNotNull(resolver.openInputStream(document)).use { input ->
                copyModelDownload(input, object : java.io.OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, off: Int, len: Int) {} }, expected, { ensureActive() }, {})
            }
            val previous = document.toString()
            document = checkNotNull(Docs.renameDocument(resolver, document, expected.filename)) { "Cannot finish the model file." }
            pending(document.toString(), true)
            pending(previous, false)
            adoptDownload(document)
            complete = true
            mutable.update { it.copy(status = "Downloaded ${expected.filename}") }
        } finally {
            if (complete || runCatching { Docs.deleteDocument(resolver, document) }.getOrDefault(false)) pending(document.toString(), false)
        }
    }

    private fun launch(block: suspend CoroutineScope.() -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, error = null, status = "", bytes = 0, total = 0) }
        work = scope.launch(Dispatchers.IO) {
            try { block() }
            catch (e: CancellationException) { mutable.update { it.copy(status = "Download canceled") }; throw e }
            catch (e: Exception) {
                mutable.update { if (isActive) it.copy(error = e.message ?: "Cannot access model files.")
                    else it.copy(status = "Download canceled", error = null) }
            }
            catch (e: LinkageError) { mutable.update { it.copy(error = e.message ?: "Cannot inspect this model.") } }
            finally { call = null; mutable.update { it.copy(busy = false, downloading = null) } }
        }
    }
    fun cancel() { work?.cancel(); call?.cancel() }
}
