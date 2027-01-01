package dev.kalle.aichat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class KeepItem(val id: String, val text: String, val checked: Boolean, val section: Boolean = false) {
    fun json() = JSONObject().put("id", id).put("text", text).put("checked", checked && !section).put("section", section)
}
internal data class KeepContent(val title: String, val body: String, val items: List<KeepItem>? = null) {
    fun json() = JSONObject().put("title", title).put("body", body).apply {
        items?.let { put("items", JSONArray(it.map(KeepItem::json))) }
    }
    val preview get() = items?.joinToString("\n") { if (it.section) "— ${it.text} —" else (if (it.checked) "☑ " else "☐ ") + it.text } ?: body
    val summary get() = copy(body = body.take(400), items = items?.take(8)).preview
    fun applyTo(note: Note, itemIds: Map<String, String> = emptyMap()): Note {
        val existing = note.items.associateBy { itemIds[it.id] ?: it.id }
        return note.copy(title = title, body = body, checklist = items != null, items = items?.map { row ->
        val old = (existing[row.id] ?: CheckItem(id = row.id, section = row.section,
            timestamp = System.currentTimeMillis().takeIf { !row.section && note.effectiveKind() == TimestampedList.KIND }))
        old.copy(text = row.text, checked = row.checked && !row.section, section = row.section,
            // Keep can turn an existing item into a heading without changing its ID.
            colorBelow = old.colorBelow || (row.section && !old.section && old.sectionColor == null),
            checkedAt = if (old.checked && row.checked && !row.section) old.checkedAt else 0)
        } ?: emptyList())
    }
    companion object { fun read(json: JSONObject): KeepContent {
        val rows = json.optJSONArray("items")
        return KeepContent(json.getString("title"), json.getString("body"), rows?.let { array -> List(array.length()) {
            val row = array.getJSONObject(it)
            KeepItem(row.getString("id"), row.getString("text"), row.getBoolean("checked"), row.optBoolean("section"))
        } })
    } }
}
internal fun Note.keepContent(itemIds: Map<String, String> = emptyMap()): KeepContent {
    if (!checklist) return KeepContent(title, body)
    val rows = items.map { KeepItem(itemIds[it.id] ?: it.id, it.text, it.checked && !it.section, it.section) }
    return KeepContent(title, "", if (rows.any { it.section }) rows else rows.filterNot { it.checked } + rows.filter { it.checked })
}
internal data class KeepChoice(val id: String, val content: KeepContent)
internal data class KeepLink(val remoteId: String, val localId: String, val base: KeepContent, val synced: Long = 0,
                             val itemIds: Map<String, String> = emptyMap(), val pendingCreate: Boolean = false) {
    fun json() = JSONObject().put("remote", remoteId).put("local", localId).put("base", base.json()).put("synced", synced)
        .put("item_ids", JSONObject(itemIds)).put("create", pendingCreate)
    companion object { fun read(json: JSONObject) = KeepLink(json.getString("remote"), json.getString("local"),
        KeepContent.read(json.getJSONObject("base")), json.optLong("synced"), json.optJSONObject("item_ids")?.let { ids ->
            ids.keys().asSequence().associateWith { ids.getString(it) }
        } ?: emptyMap(), json.optBoolean("create")) }
}
internal data class KeepAccount(val email: String = "", val token: String = "", val device: String = newKeepDevice(),
                                val links: List<KeepLink> = emptyList(), val syncState: JSONObject? = null,
                                val detached: List<KeepLink> = emptyList()) {
    val link get() = links.firstOrNull() // Diagnostic compatibility with the original one-entry record.
    fun json() = JSONObject().put("email", email).put("token", token).put("device", device)
        .put("links", JSONArray(links.map(KeepLink::json))).put("detached", JSONArray(detached.map(KeepLink::json)))
        .put("state", syncState ?: JSONObject.NULL)
    companion object {
        fun read(json: JSONObject): KeepAccount {
            fun rows(key: String) = json.optJSONArray(key)?.let { array -> List(array.length()) { KeepLink.read(array.getJSONObject(it)) } }.orEmpty()
            val links = if (json.has("links")) rows("links") else listOfNotNull(json.optJSONObject("link")?.let(KeepLink::read))
            return KeepAccount(json.getString("email"), json.getString("token"), json.getString("device"), links,
                json.optJSONObject("state"), rows("detached"))
        }
    }
}
private fun newKeepDevice() = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
internal fun newKeepNodeId() = System.currentTimeMillis().toString(16) + "." + newKeepDevice()

internal fun scopedKeepState(state: JSONObject?, identities: Set<String>): JSONObject? {
    if (state == null || identities.isEmpty()) return null
    val copy = JSONObject(state.toString())
    val nodes = copy.optJSONArray("nodes") ?: JSONArray()
    val allowed = identities.toMutableSet()
    var changed: Boolean
    do {
        changed = false
        for (index in 0 until nodes.length()) {
            val node = nodes.getJSONObject(index)
            if (node.optString("parentId") in allowed && allowed.add(node.getString("id"))) changed = true
        }
    } while (changed)
    val selected = (0 until nodes.length()).map(nodes::getJSONObject).filter { it.getString("id") in allowed }
    val labels = selected.flatMap { node -> node.optJSONArray("labelIds")?.let { array ->
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.optString("labelId") }
    }.orEmpty() }.toSet()
    val definitions = copy.optJSONArray("labels") ?: JSONArray()
    copy.put("nodes", JSONArray(selected)).put("labels", JSONArray((0 until definitions.length()).map(definitions::getJSONObject)
        .filter { it.optString("mainId") in labels }))
    copy.put("scope", if (identities.size == 1) identities.single() else JSONArray(identities.sorted()))
    return copy
}

/** Credentials, linked baselines and the scoped checkpoint stay encrypted outside Android backup. */
internal class KeepVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "google-keep.enc"))
    private val alias = "sirknote-google-keep-v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun load(): KeepAccount {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return KeepAccount()
        val bytes = file.openRead().use { it.readBytes() }
        require(bytes.size in 29..16777216)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return KeepAccount.read(JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)))
    }
    fun save(account: KeepAccount) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(account.json().toString().toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) } catch (t: Throwable) { file.failWrite(output); throw t }
    }
    fun clear() = file.delete()
}

internal interface KeepRemote {
    suspend fun call(method: String, account: KeepAccount, vararg args: String): JSONObject
    suspend fun reset() {}
}
internal class PhoneKeepRemote(private val context: Context, private val diagnostics: BatteryDiagnostics? = null) : KeepRemote {
    override suspend fun reset(): Unit = withContext(Dispatchers.IO) {
        if (Python.isStarted()) Python.getInstance().getModule("keep_bridge").callAttr("clear_session")
        Unit
    }
    override suspend fun call(method: String, account: KeepAccount, vararg args: String): JSONObject = withContext(Dispatchers.IO) {
        synchronized(PhoneKeepRemote::class.java) {
            if (!Python.isStarted()) {
                // Floating an editor backgrounds the activity. There is no in-memory
                // catalogue to release until Keep has actually started its runtime.
                if (method == "clear_catalog") return@withContext JSONObject()
                Python.start(AndroidPlatform(context.applicationContext))
            }
        }
        val bridge = Python.getInstance().getModule("keep_bridge")
        val recording = diagnostics?.state?.value?.recording == true
        JSONObject(if (recording) bridge.callAttr("diagnostic_call", method, account.email, account.token, account.device, *args).toString()
            else bridge.callAttr(method, account.email, account.token, account.device, *args).toString())
    }
}

internal data class KeepUi(val ready: Boolean = false, val email: String = "", val tokenSaved: Boolean = false,
    val busy: Boolean = false, val status: String = "", val error: String? = null,
    val activity: NotesActivity? = null,
    val entryActivity: Map<String, KeepEntryActivity> = emptyMap(),
    val choices: List<KeepChoice> = emptyList(), val catalogLoaded: Boolean = false,
    val links: List<KeepLink> = emptyList(), val conflicts: Map<String, KeepContent> = emptyMap(),
    val entryErrors: Map<String, String> = emptyMap(), val selection: Map<String, Boolean> = emptyMap(),
    val pending: Set<String> = emptySet(),
    val retryAt: Long = 0, val needsReconnect: Boolean = false, val credentialsVersion: Int = 0)

internal const val KEEP_SYNC_INTERVAL = 30 * 60_000L

internal class KeepSync(context: Context, private val scope: CoroutineScope, private val notes: NotesController,
                        private val remote: KeepRemote = PhoneKeepRemote(context),
                        private val clock: () -> Long = System::currentTimeMillis,
                        private val waitForTick: suspend (Long) -> Unit = { delay(it) },
                        private val diagnostics: BatteryDiagnostics? = null) {
    private val vault = KeepVault(context)
    private val selections = context.getSharedPreferences("keep-selection-intents", Context.MODE_PRIVATE)
    private var account = KeepAccount()
    private val mutable = MutableStateFlow(KeepUi())
    val ui = mutable.asStateFlow()
    private val mutex = kotlinx.coroutines.sync.Mutex()
    private var polling: Job? = null
    private var failures = 0
    private var catalogAt = Long.MIN_VALUE
    private var catalogQueued = false
    private var syncQueued = false
    private var pendingExport: String? = null

    init {
        notes.useKeepLinks(null)
        scope.launch {
            var last: Map<String, KeepContent>? = null
            notes.ui.collect { state ->
                if (!state.ready) return@collect
                val current = account.links.mapNotNull { link ->
                    state.notes.find { it.id == link.localId }?.let { link.remoteId to it.keepContent(link.itemIds) }
                }.toMap()
                if (last != null && current != last && account.links.isNotEmpty()) {
                    delay(900)
                    val latest = notes.ui.value.notes
                    if (account.links.any { link -> latest.find { it.id == link.localId }?.keepContent(link.itemIds) != link.base }) sync("linked note changed")
                }
                last = current
            }
        }
        scope.launch {
            try {
                account = withContext(Dispatchers.IO) { vault.load() }
                val desired = selections.all.mapNotNull { (key, value) -> if (value is Boolean) key to value else null }.toMap()
                publish { it.copy(ready = true, selection = desired) }
                retrySelections()
            }
            catch (_: Exception) { mutable.update { it.copy(ready = true, error = "Could not unlock Keep credentials. Reconnect in Credentials.") } }
        }
    }
    private fun publish(transform: (KeepUi) -> KeepUi = { it }) {
        notes.useKeepLinks(account.links.map { it.localId }.toSet())
        mutable.update {
            transform(it.copy(email = account.email, tokenSaved = account.token.isNotBlank(), links = account.links))
        }
    }
    private suspend fun persist(next: KeepAccount) {
        // Protect new links immediately and removed links until the save succeeds.
        notes.useKeepLinks((account.links + next.links).map { it.localId }.toSet())
        try {
            withContext(Dispatchers.IO) { vault.save(next) }
            account = next
        } finally {
            notes.useKeepLinks(account.links.map { it.localId }.toSet())
        }
        publish()
    }
    private fun coolingDown() = clock() < mutable.value.retryAt
    private fun recovered() { failures = 0; mutable.update { it.copy(retryAt = 0, needsReconnect = false, error = null) } }
    private fun operation(status: String, finish: () -> Unit = {}, block: suspend () -> Unit) {
        scope.launch {
            mutable.first { it.ready }
            mutex.lock()
            var failed = false
            mutable.update { it.copy(busy = true, status = status, activity = NotesActivity("Syncing Keep", busy = true)) }
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: KeepReportedError) { failed = true }
            catch (_: Exception) { failed = true; mutable.update { it.copy(error = "Google Keep could not complete this operation. Your local edits are kept.") } }
            finally {
                mutable.update { state ->
                    val failure = if (failed) state.error ?: "Failed to fetch" else state.entryErrors.values.firstOrNull()
                        ?: "Review Keep conflict".takeIf { state.conflicts.isNotEmpty() }
                    state.copy(busy = false, status = "", activity = failure?.let {
                        NotesActivity(shortActivityError(it, keep = true), failed = true, detail = it) })
                }
                finish(); mutex.unlock()
            }
        }
    }
    private fun checkpointFits(state: JSONObject): Boolean {
        val ids = when (val raw = state.opt("scope")) {
            is String -> setOf(raw)
            is JSONArray -> (0 until raw.length()).map { raw.getString(it) }.toSet()
            else -> emptySet()
        }
        return ids.isNotEmpty() && ids.all { id -> account.links.any { it.remoteId == id } }
    }
    private suspend fun call(method: String, vararg args: String, reason: String = method) = callAs(account, method, *args, reason = reason)
    private suspend fun callAs(credentials: KeepAccount, method: String, vararg args: String, reason: String = method): JSONObject =
        diagnostics.measure(when (method) {
            "sync_entries" -> "Keep sync"
            "list_notes" -> "Keep catalog"
            "merge_snapshots" -> "Keep merge"
            else -> "Keep operation"
        }, reason) { span ->
        span?.executing()
        val result = remote.call(method, credentials, *args)
        span?.http(result.optJSONObject("_diagnostics"))
        result.remove("_diagnostics")
        result.optString("error").takeIf { it.isNotBlank() }?.let { message ->
            result.optJSONObject("state")?.takeIf(::checkpointFits)?.let { persist(account.copy(syncState = it)) }
            val reconnect = result.optString("code") == "authentication"
            if (method != "exchange_token") failures++
            val retry = if (method == "exchange_token" || reconnect) 0L else clock() + keepRetryDelay(failures, result.optInt("retry_after"))
            mutable.update { it.copy(error = message, retryAt = if (method == "exchange_token") it.retryAt else retry,
                needsReconnect = if (method == "exchange_token") it.needsReconnect else reconnect) }
            throw KeepReportedError()
        }
        if (method != "exchange_token" && method != "merge_snapshots") recovered()
        result
    }
    private class KeepReportedError : Exception()

    fun connect(email: String, token: String, exchangeCookie: Boolean = false) {
        val address = email.trim()
        val secret = token.trim().ifBlank { account.token.takeIf { address.equals(account.email, true) }.orEmpty() }
        if (!address.contains('@') || secret.isBlank()) { mutable.update { it.copy(error = "Enter your Google email and sign-in cookie or master token.") }; return }
        if (!exchangeCookie && token.trim().startsWith("oauth2_")) {
            mutable.update { it.copy(error = "Choose Sign-in cookie for this oauth_token value.") }; return
        }
        operation("Connecting…") {
            val master = if (exchangeCookie && token.isNotBlank()) callAs(account.copy(email = address, token = secret), "exchange_token").getString("token") else secret
            check(master.isNotBlank())
            val same = address.equals(account.email, true)
            if (!same) { selections.edit().clear().commit(); mutable.update { it.copy(selection = emptyMap()) } }
            persist(account.copy(email = address, token = master, links = if (same) account.links else emptyList(),
                detached = if (same) account.detached else emptyList(), syncState = account.syncState.takeIf { same }))
            recovered()
            catalogAt = Long.MIN_VALUE
            mutable.update { it.copy(choices = emptyList(), catalogLoaded = false, credentialsVersion = it.credentialsVersion + 1) }
            val export = pendingExport
            if (export != null) { pendingExport = null; exportNow(export) }
            loadCatalog()
            retrySelections()
        }
    }
    private suspend fun loadCatalog() {
        val rows = call("list_notes").getJSONArray("notes")
        val choices = List(rows.length()) { rows.getJSONObject(it).let { row -> KeepChoice(row.getString("id"), KeepContent.read(row)) } }
        catalogAt = clock()
        mutable.update { it.copy(choices = choices, catalogLoaded = true) }
    }
    fun ensureCatalogFresh(force: Boolean = false) {
        if (!mutable.value.ready || account.token.isBlank() || catalogQueued || coolingDown()) return
        if (!force && catalogAt != Long.MIN_VALUE && clock() - catalogAt < KEEP_SYNC_INTERVAL) return
        catalogQueued = true
        operation("Loading Keep…", finish = { catalogQueued = false }) {
            if (!coolingDown() && (force || catalogAt == Long.MIN_VALUE || clock() - catalogAt >= KEEP_SYNC_INTERVAL)) loadCatalog()
        }
    }
    fun setSelected(id: String, selected: Boolean) {
        if (id in mutable.value.pending) return
        if (!selections.edit().putBoolean(id, selected).commit()) {
            mutable.update { it.copy(error = "Could not save this Keep selection.") }; return
        }
        mutable.update { it.copy(selection = it.selection + (id to selected)) }
        queueSelection(id, selected)
    }
    private fun retrySelections() {
        if (account.token.isBlank() || coolingDown() || mutable.value.needsReconnect) return
        mutable.value.selection.forEach { (id, selected) -> if (id !in mutable.value.pending) queueSelection(id, selected) }
    }
    private fun queueSelection(id: String, selected: Boolean) {
        if (id in mutable.value.pending) return
        var completed = false
        mutable.update { it.copy(pending = it.pending + id) }
        operation(if (selected) "Linking…" else "", finish = {
            if (completed && mutable.value.selection[id] == selected) {
                selections.edit().remove(id).commit()
                mutable.update { it.copy(selection = it.selection - id) }
            }
            mutable.update { it.copy(pending = it.pending - id) }
        }) {
            notes.ui.first { it.ready }
            if (mutable.value.selection[id] != selected || account.token.isBlank()) return@operation
            if (!selected) {
                account.links.find { it.remoteId == id }?.let { removed ->
                    val remaining = account.links.filterNot { it.remoteId == id }
                    persist(account.copy(links = remaining, detached = account.detached.filterNot { it.remoteId == id } + removed,
                        syncState = scopedKeepState(account.syncState, remaining.map { it.remoteId }.toSet())))
                    mutable.update { it.copy(conflicts = it.conflicts - id, entryErrors = it.entryErrors - id) }
                }
            } else if (account.links.none { it.remoteId == id }) {
                if (coolingDown()) return@operation
                val result = call("read_note", id, JSONArray(account.links.map { it.remoteId }).toString())
                val content = KeepContent.read(result.getJSONObject("content"))
                val remembered = account.detached.find { it.remoteId == id && (it.base.items != null) == (content.items != null) &&
                    notes.ui.value.notes.any { note -> note.id == it.localId && note.checklist == (content.items != null) } }
                val link = remembered ?: KeepLink(id, notes.importKeep(content), content, clock())
                persist(account.copy(links = account.links + link, detached = account.detached.filterNot { it.remoteId == id }, syncState = result.optJSONObject("state")))
                mutable.update { it.copy(entryActivity = it.entryActivity + (link.localId to KeepEntryActivity(KeepPhase.SUCCESS))) }
                if (remembered != null && !syncQueued) syncBatch()
            }
            completed = true
        }
    }
    fun exportNote(id: String) {
        pendingExport = id
        operation("Creating in Keep…") {
            if (account.token.isBlank()) return@operation
            pendingExport = null; exportNow(id)
        }
    }
    private fun planItems(note: Note, link: KeepLink): KeepLink {
        val ids = link.itemIds.toMutableMap()
        note.items.forEach { row ->
            if (row.id !in ids && !row.id.matches(Regex("[0-9a-f]{10,16}\\.[0-9a-f]{16}"))) ids[row.id] = newKeepNodeId()
        }
        return link.copy(itemIds = ids)
    }
    private suspend fun exportNow(id: String) {
        notes.ui.first { it.ready }
        val note = notes.ui.value.notes.find { it.id == id && it.promptTemplate == null } ?: return
        if (account.links.any { it.localId == id }) return
        val previous = account.detached.find { it.localId == id }
        val link = previous ?: planItems(note, KeepLink(newKeepNodeId(), id, note.keepContent(), pendingCreate = true)).let {
            it.copy(base = note.keepContent(it.itemIds))
        }
        persist(account.copy(links = account.links + link, detached = account.detached.filterNot { it.localId == id }))
        if (!coolingDown()) syncBatch()
    }
    fun resync() {
        val state = mutable.value
        when {
            state.needsReconnect || !state.tokenSaved -> markLinkedFailure("Invalid Keep token")
            coolingDown() -> markLinkedFailure(state.error ?: "Try again shortly")
            else -> sync()
        }
    }
    private fun markLinkedFailure(message: String) {
        mutable.update { state -> state.copy(activity = NotesActivity(message, failed = true),
            entryActivity = state.entryActivity + account.links.filter { state.selection[it.remoteId] != false }
                .associate { it.localId to KeepEntryActivity(KeepPhase.FAILED, message) }) }
    }
    fun sync(reason: String = "manual sync") {
        if (syncQueued || !mutable.value.ready || account.token.isBlank() || coolingDown() || mutable.value.needsReconnect) return
        retrySelections()
        syncQueued = true
        operation("Syncing…", finish = { syncQueued = false }) { syncBatch(reason = reason) }
    }
    private suspend fun syncBatch(resolutionId: String? = null, resolution: String = "", reason: String = "selection or conflict") {
        if (coolingDown() || account.token.isBlank()) return
        notes.ui.first { it.ready }
        val planned = account.links.map { link -> notes.ui.value.notes.find { it.id == link.localId }?.let { planItems(it, link) } ?: link }
        // Persist generated Google IDs before uploading, so an interrupted response cannot create duplicates.
        if (planned != account.links) persist(account.copy(links = planned))
        val sent = mutableMapOf<String, KeepContent>()
        val requests = JSONArray()
        account.links.forEach { link ->
            if (mutable.value.selection[link.remoteId] == false) return@forEach
            val note = notes.ui.value.notes.find { it.id == link.localId }
            if (note == null || note.checklist != (link.base.items != null)) {
                mutable.update { it.copy(entryErrors = it.entryErrors + (link.remoteId to "Local entry unavailable"),
                    entryActivity = it.entryActivity + (link.localId to KeepEntryActivity(KeepPhase.FAILED, "Local entry unavailable"))) }
            } else {
                val content = note.keepContent(link.itemIds)
                sent[link.remoteId] = content
                requests.put(JSONObject().put("id", link.remoteId).put("base", link.base.json()).put("local", content.json())
                    .put("create", link.pendingCreate).apply {
                        if (resolutionId == link.remoteId) { put("resolution", resolution); put("expected_remote", mutable.value.conflicts[link.remoteId]?.json()) }
                    })
            }
        }
        if (requests.length() == 0) return
        val participants = account.links.filter { it.remoteId in sent }
        val prior = mutable.value.entryActivity
        val succeeded = mutableSetOf<String>()
        var completed = false
        var cancelled = false
        mutable.update { state -> state.copy(entryActivity = state.entryActivity + participants.associate {
            it.localId to KeepEntryActivity(KeepPhase.SYNCING) }) }
        try {
        val result = call("sync_entries", requests.toString(), account.syncState?.toString() ?: "null", reason = reason)
        val results = result.getJSONObject("results")
        val updated = account.links.toMutableList()
        for ((index, link) in account.links.withIndex()) {
            if (mutable.value.selection[link.remoteId] == false) continue
            val reply = results.optJSONObject(link.remoteId) ?: continue
            reply.optString("error").takeIf { it.isNotBlank() }?.let { error ->
                mutable.update { it.copy(entryErrors = it.entryErrors + (link.remoteId to error)) }
            }
            val conflict = reply.optJSONObject("conflict")?.let(KeepContent::read)
            if (conflict != null) {
                mutable.update { it.copy(conflicts = it.conflicts + (link.remoteId to conflict)) }
                continue
            }
            val content = reply.optJSONObject("content")?.let(KeepContent::read) ?: continue
            val changes = reply.optJSONObject("id_map")?.let { ids -> ids.keys().asSequence().associateWith { ids.getString(it) } }.orEmpty()
            val ids = link.itemIds.mapValues { (_, remote) -> changes[remote] ?: remote } + changes
            val current = notes.ui.value.notes.find { it.id == link.localId }
            var base = content
            if (current != null) {
                val latest = current.keepContent(ids)
                var apply = content
                if (latest != sent[link.remoteId]) {
                    val rebased = call("merge_snapshots", sent.getValue(link.remoteId).json().toString(), latest.json().toString(), content.json().toString())
                    val merged = rebased.optJSONObject("content")?.let(KeepContent::read)
                    if (merged != null && notes.ui.value.notes.find { it.id == link.localId }?.keepContent(ids) == latest) apply = merged
                    else { apply = latest; base = sent.getValue(link.remoteId) }
                }
                if (notes.ui.value.notes.find { it.id == link.localId }?.keepContent(ids) == latest && apply != latest)
                    notes.edit(link.localId) { apply.applyTo(it, ids) }
            }
            updated[index] = link.copy(base = base, synced = clock(), itemIds = ids, pendingCreate = false)
            succeeded += link.remoteId
            mutable.update { it.copy(conflicts = it.conflicts - link.remoteId, entryErrors = it.entryErrors - link.remoteId) }
        }
        persist(account.copy(links = updated, syncState = result.optJSONObject("state") ?: account.syncState))
        completed = true
        } catch (e: CancellationException) { cancelled = true; throw e }
        finally {
            mutable.update { state -> state.copy(entryActivity = state.entryActivity + participants.associate { link ->
                val failure = state.entryErrors[link.remoteId]
                    ?: "Review conflicting edits".takeIf { link.remoteId in state.conflicts }
                    ?: (state.error ?: "Google Keep sync failed").takeIf { !completed }
                    ?: "No sync result for this note".takeIf { link.remoteId !in succeeded }
                link.localId to if (cancelled) prior[link.localId] ?: KeepEntryActivity(KeepPhase.IDLE)
                    else if (failure != null) KeepEntryActivity(KeepPhase.FAILED, failure)
                    else KeepEntryActivity(KeepPhase.SUCCESS)
            }) }
        }
    }
    fun resolve(id: String, resolution: String) = operation("Merging…") { syncBatch(id, resolution) }
    fun forget() = operation("") {
        try { remote.reset() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        withContext(Dispatchers.IO) { vault.clear() }
        account = KeepAccount(); failures = 0; catalogAt = Long.MIN_VALUE
        notes.useKeepLinks(emptySet())
        selections.edit().clear().commit(); pendingExport = null
        mutable.value = KeepUi(ready = true)
    }
    fun setForeground(active: Boolean) {
        polling?.cancel()
        if (active) polling = scope.launch {
            mutable.first { it.ready }
            notes.ui.first { it.ready }
            sync("foreground")
        }
        else scope.launch {
            mutex.lock()
            try { remote.call("clear_catalog", account) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            finally { mutex.unlock() }
        }
    }
}
