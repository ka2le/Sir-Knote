package dev.kalle.aichat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun KeepManager(vm: ChatViewModel, dismiss: () -> Unit, keep: KeepSync = vm.keep, initialLocalId: String? = null) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Tool(R.drawable.ic_back, "Close Google Keep".ui(), tint = Ink, action = dismiss)
                Text("Google Keep", Modifier.weight(1f), color = Ink, style = Type.heading)
            }
            KeepSyncScreen(vm, keep, initialLocalId)
        }
    }
}

@Composable
internal fun KeepSyncScreen(vm: ChatViewModel, keep: KeepSync = vm.keep, initialLocalId: String? = null) {
    val state by keep.ui.collectAsStateWithLifecycle()
    val notes by vm.notes.ui.collectAsStateWithLifecycle()
    var email by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var cookieInput by rememberSaveable { mutableStateOf(true) }
    var credentials by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var reviewing by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialLocalId, state.ready) {
        if (initialLocalId != null && state.ready) {
            val link = state.links.find { it.localId == initialLocalId }
            query = notes.notes.find { it.id == initialLocalId }?.heading.orEmpty()
            reviewing = link?.remoteId?.takeIf { it in state.conflicts }
        }
    }
    val focus = LocalFocusManager.current
    val uri = LocalUriHandler.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.email) { email = state.email }
    LaunchedEffect(state.credentialsVersion) {
        if (state.credentialsVersion > 0) { token = ""; credentials = false }
    }
    LaunchedEffect(state.needsReconnect) { if (state.needsReconnect) credentials = true }
    LaunchedEffect(state.ready, state.tokenSaved) { if (state.ready && state.tokenSaved) keep.ensureCatalogFresh() }
    LaunchedEffect(query) { kotlinx.coroutines.delay(350); keep.ensureCatalogFresh() }
    LaunchedEffect(state.retryAt) {
        now = System.currentTimeMillis()
        while (now < state.retryAt) { kotlinx.coroutines.delay(1000); now = System.currentTimeMillis() }
    }
    val cooling = now < state.retryAt
    val links = state.links.associateBy { it.remoteId }
    val catalog = state.choices.associateBy { it.id }
    val rows = (links.keys + catalog.keys).map { id ->
        val link = links[id]
        val local = notes.notes.find { it.id == link?.localId }
        KeepChoice(id, local?.keepContent(link?.itemIds.orEmpty()) ?: catalog[id]?.content ?: link!!.base)
    }.filter { it.content.title.contains(query, true) || it.content.preview.contains(query, true) }
        .sortedBy { it.content.title.lowercase() }
    LazyVerticalGrid(columns = GridCells.Fixed(2), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                if (!state.ready) CircularProgressIndicator(Modifier.padding(vertical = 16.dp).size(18.dp), color = Mint)
                else if (state.tokenSaved && !credentials) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(state.email, Modifier.weight(1f), color = Muted, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (state.busy) CircularProgressIndicator(Modifier.size(14.dp), color = Mint, strokeWidth = 1.5.dp)
                        Tool(R.drawable.ic_settings, "Keep credentials".ui()) { credentials = true }
                    }
                } else {
                    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
                            label = { Text("Google email".ui()) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(cookieInput, { if (!cookieInput) { cookieInput = true; token = "" } }, enabled = !state.busy, label = { Text("Sign-in cookie".ui()) })
                            FilterChip(!cookieInput, { if (cookieInput) { cookieInput = false; token = "" } }, enabled = !state.busy, label = { Text("Master token".ui()) })
                        }
                        OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
                            label = { Text(if (cookieInput) "oauth_token cookie".ui() else "Master token".ui()) }, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            placeholder = if (state.tokenSaved) { { Text("Saved · leave blank to keep".ui()) } } else null)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            PrimaryButton("Connect".ui(), enabled = !state.busy && !cooling) { focus.clearFocus(); keep.connect(email, token, cookieInput) }
                            QuietButton("Sign-in help".ui()) { help = true }
                            if (state.tokenSaved) {
                                QuietButton("Forget".ui(), color = Muted, enabled = !state.busy) { token = ""; keep.forget() }
                                Tool(R.drawable.ic_close, "Close credentials".ui()) { credentials = false }
                            }
                        }
                    }
                }
                state.error?.let { Text(it.messageText(), color = Danger, style = Type.small, modifier = Modifier.padding(vertical = 8.dp)) }
                if (cooling) Text(ui("Retry in @1s", (state.retryAt - now + 999) / 1000), color = Muted, style = Type.small)
                if (state.tokenSaved) {
                    PlainField(query, { query = it }, "Search Keep".ui(), Modifier.fillMaxWidth())
                    Hairline()
                    if (rows.isEmpty() && !state.busy) Text(if (state.catalogLoaded) "No matching notes or lists".ui() else "Loading Keep…".ui(),
                        Modifier.padding(vertical = 20.dp), color = Muted, style = Type.small)
                }
            }
        }
        if (state.tokenSaved) items(rows, key = { it.id }) { choice ->
            val selected = state.selection[choice.id] ?: (choice.id in links)
            val pending = choice.id in state.pending
            val local = notes.notes.find { it.id == links[choice.id]?.localId }
            val note = local ?: choice.content.applyTo(Note(id = choice.id, checklist = choice.content.items != null))
            Column {
                NoteOverviewEntry(note, Modifier.toggleable(selected, enabled = !pending && notes.ready && (!cooling || selected), role = Role.Checkbox) {
                    keep.setSelected(choice.id, it)
                }, indicators = {
                    Tick(selected, note.displayHeading, null, Modifier.padding(start = 6.dp).size(24.dp))
                }, photos = {
                    if (note.photos.isNotEmpty()) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        note.photos.take(2).forEach { PhotoImage(vm.notes.image(it), it.name, Modifier.size(46.dp), 112) }
                    }
                }) {
                    FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (pending) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = Mint)
                        val filled = note.items.filter { !it.section && it.text.isNotBlank() }
                        val stamp = listOfNotNull(local?.let { shortDate(it.updated) },
                            if (note.checklist && filled.isNotEmpty()) "${filled.count { it.checked }}/${filled.size}" else null).joinToString("  ·  ")
                        if (stamp.isNotEmpty()) Text(stamp.uppercase(), style = Type.meta, color = Faint)
                        notes.catalog.filter { it.name in note.tags }.forEach { TagInline(it.label, Color(it.color)) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        state.entryErrors[choice.id]?.let { Text(it.messageText(), color = Danger, style = Type.small) }
                        if (choice.id in state.conflicts) QuietButton("Review conflicting edits".ui()) { reviewing = choice.id }
                    }
                }
                Hairline()
            }
        }
    }
    if (help) AlertDialog(onDismissRequest = { help = false }, containerColor = Panel, title = { Text("Google sign-in".ui()) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("On a computer, sign in to Google EmbeddedSetup and accept. The final page may keep loading.".ui())
            Text("In browser developer tools → Application → Cookies → accounts.google.com, copy oauth_token. Paste it here with the same Google email and tap Connect.".ui())
            Text("The app exchanges the cookie and saves the master token encrypted on this device. Treat both like your Google password.".ui(), color = Muted)
            QuietButton("Open Google sign-in".ui()) { uri.openUri("https://accounts.google.com/EmbeddedSetup") }
        }
    }, confirmButton = { QuietButton("Done".ui()) { help = false } })
    val id = reviewing
    val remote = state.conflicts[id]
    val link = links[id]
    if (id != null && remote != null && link != null) AlertDialog(onDismissRequest = { reviewing = null }, containerColor = Panel,
        title = { Text("Conflicting edits".ui()) }, text = {
            SelectionContainer { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("App", color = Muted)
                Text(notes.notes.find { it.id == link.localId }?.keepContent(link.itemIds)?.let { "${it.title}\n${it.preview}" }.orEmpty(), color = Ink)
                Text("Google Keep", color = Muted)
                Text("${remote.title}\n${remote.preview}", color = Ink)
            } }
        }, confirmButton = { QuietButton("Use app version".ui(), enabled = !state.busy && !cooling) { keep.resolve(id, "local"); reviewing = null } },
        dismissButton = { QuietButton("Use Keep version".ui(), enabled = !state.busy && !cooling) { keep.resolve(id, "remote"); reviewing = null } })
}
