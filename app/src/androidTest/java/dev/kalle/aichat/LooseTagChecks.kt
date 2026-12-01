package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

internal fun Instrumentation.looseTagChecks(context: Context, large: Boolean, render: Boolean = true) = runBlocking {
    suspend fun main(action: () -> Unit) = withContext(Dispatchers.Main) { action() }
    // Start from the previous database version and preserve tag identities/assignments.
    context.openOrCreateDatabase("notes.db", 0, null).use { db ->
        db.execSQL("CREATE TABLE note(id TEXT PRIMARY KEY, data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE tag(id TEXT PRIMARY KEY,name TEXT NOT NULL UNIQUE COLLATE NOCASE,color INTEGER NOT NULL,description TEXT NOT NULL DEFAULT '',shorthand TEXT NOT NULL,title_draft TEXT)")
        starterTags.forEach { db.execSQL("INSERT INTO tag VALUES(?,?,?,?,?,NULL)", arrayOf<Any>(it.id,it.name,it.color,it.meaning,it.shorthand)) }
        db.version = 3
    }
    val fixtures = listOf(
        Note(id="first",checklist=false,title="Harry Potter game",body="A game idea based on Harry Potter",tags=setOf("Idea"),updated=4),
        Note(id="second",checklist=false,title="Harry Potter spells",body="More game ideas for Harry Potter",tags=setOf("Work"),updated=3),
        Note(id="special",checklist=true,title="Shopping",listKind="shopping",tags=setOf("Food"),updated=2),
        Note(id="linked",checklist=true,title="Linked list",tags=setOf("Organisation"),updated=1)
    ).map { it.copy(summary="Existing context · Existing point",summaryRevision=it.revision) }
    NoteStore(context).use { store ->
        check(store.load().second == starterTags)
        store.write(fixtures.map { NoteChange(it.id,it) }, (1..24).map { NoteTag("Subject $it",starterTags[it%8].color,id="subject-$it",loose=true) })
    }
    val account=JSONObject().put("client_id","fixture").put("label","Fixture").put("subject","fixture-user")
        .put("model",CloudProtocol.DEFAULT_MODEL).put("scope",CloudProtocol.SCOPES).put("access_token","fixture-access").put("expires_at",System.currentTimeMillis()+3600000)
    CloudCredentials(context).save(JSONObject().put("host","urn:uuid:${newId()}").put("active","fixture").put("accounts",JSONArray().put(account)))
    val calls=AtomicInteger()
    val http=okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
        val request=chain.request()
        val body=if(request.url.encodedPath.endsWith("/models")) """{"models":[{"slug":"gpt-6-luna","display_name":"Fixture","visibility":"list"}]}""" else {
            calls.incrementAndGet()
            JSONObject().put("object","response").put("status","completed").put("output",JSONArray().put(JSONObject()
                .put("type","message").put("role","assistant").put("status","completed").put("content",JSONArray().put(JSONObject()
                    .put("type","output_text").put("text","""{"tags":["Game","Idea"],"new_tags":["Harry Potter"],"evidence":[{"tag":"Game","note_ids":["n1","n2"]},{"tag":"Idea","note_ids":["n1","n2"]},{"tag":"Harry Potter","note_ids":["n1","n2"]}],"summary":"Harry Potter · A game idea"}"""))))).toString()
        }
        okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture").body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    val cloud=withContext(Dispatchers.Main) { CloudWorkbench(context,scope,httpClient=http).also { it.foreground() } }
    val engine=Inference(context,cloud)
    val controller=withContext(Dispatchers.Main) { NotesController(context,scope,engine) }
    val model=ModelFile(Uri.parse("codex://fixture"),"Fixture",false)
    var activity: MainActivity? = null
    val output=File(targetContext.cacheDir,"loose-tags-${if(large) "large" else "normal"}").apply { mkdirs() }
    fun nodes(): List<AccessibilityNodeInfo> {
        val all=mutableListOf<AccessibilityNodeInfo>()
        fun visit(n:AccessibilityNodeInfo) { all+=n; for(i in 0 until n.childCount) n.getChild(i)?.let(::visit) }
        uiAutomation.clearCache();uiAutomation.rootInActiveWindow?.let(::visit);return all
    }
    suspend fun label(text:String): AccessibilityNodeInfo=withTimeout(8000) {
        var found:AccessibilityNodeInfo?=null
        while(found==null) { found=nodes().firstOrNull { it.text?.toString()?.lines()?.contains(text)==true || it.contentDescription?.toString()==text };if(found==null) delay(100) };found
    }
    suspend fun tap(text:String) {
        var n=label(text);while(!n.isClickable && !n.isEditable && n.parent!=null) n=n.parent
        val r=Rect().also(n::getBoundsInScreen);val t=SystemClock.uptimeMillis()
        for(a in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) MotionEvent.obtain(t,t+a*40L,a,r.exactCenterX(),r.exactCenterY(),0).also { sendPointerSync(it);it.recycle() }
        delay(350)
    }
    fun capture(name:String) { uiAutomation.takeScreenshot()?.let { bmp -> File(output,"$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) };bmp.recycle() } }
    try {
        withTimeout(10000) { controller.ui.first { it.ready };cloud.state.first { it.modelReady } }
        main { controller.useKeepLinks(setOf("linked"));controller.useRuntime(model,false);controller.discoverTags(fixtures.map { it.id }) }
        withTimeout(15000) { controller.ui.first { it.discovering.isEmpty() && it.tagging==null } }
        check(controller.ui.value.failed.isEmpty()) { controller.ui.value.failed.toString() }
        check(calls.get()==1)
        val state=controller.ui.value
        check(state.catalog.count { it.name=="Harry Potter" && it.loose }==1)
        check(state.notes.filter { it.id in setOf("first","second") }.all { "Harry Potter" in it.tags && "Idea" in it.tags && "Game" in it.tags })
        check("Work" in state.notes.single { it.id=="second" }.tags)
        check(state.notes.filter { it.id in setOf("special","linked") }==fixtures.filter { it.id in setOf("special","linked") })
        check(state.notes.all { it.summary=="Existing context · Existing point" })
        main { controller.undo() }
        check(controller.ui.value.notes.none { "Harry Potter" in it.tags })
        main { controller.redo() }
        if (!render) {
            main { controller.useRuntime(null,false);controller.sortOverview(NoteSort.TITLE) }
            withTimeout(5000) {
                while(NoteStore(context).use { it.load().second.none { tag -> tag.name=="Harry Potter" && tag.loose } }) delay(80)
            }
            check(context.getSharedPreferences("notes_overview",0).getString("sort","")=="TITLE")
            return@runBlocking
        }
        val screen=startActivitySync(Intent(targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        activity=screen
        main { screen.setContent { SirKnoteTheme {
            val d=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density,if(large) 1.3f else 1f)) {
                NotesScreen(controller,true,{},null,{}, {}, { _,_->null }, {})
            }
        } } }
        label("Harry Potter game");capture("overview")
        tap("Filter");tap("Find new tags in shown notes")
        withTimeout(15000) { controller.ui.first { it.discovering.isEmpty() && it.tagging==null } }
        check(calls.get()==2)
        tap("Filter");label("Configured tags");capture("filter-many")
        tap("Find tag")
        val input=nodes().first { it.isEditable }
        check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"Harry") }))
        label("Loose tags");label("Harry Potter");capture("filter-search")
        tap("Harry Potter");sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);delay(350)
        if(nodes().any { it.contentDescription?.toString()=="Find tag" }) { sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);delay(350) }
        label("Filter · 1");check(nodes().none { it.text?.toString()=="Shopping" });capture("filtered")
        tap("Sort notes: Manual order");label("Title A–Z");capture("sort")
        tap("Title A–Z");check(controller.ui.value.sort==NoteSort.TITLE)
        main {
            controller.reorderOverview("first",OverviewDrop("second",true,false))
            check(controller.ui.value.sort==NoteSort.MANUAL)
            controller.undo();check(controller.ui.value.sort==NoteSort.TITLE)
            controller.redo();check(controller.ui.value.sort==NoteSort.MANUAL)
            controller.undo();check(controller.ui.value.sort==NoteSort.TITLE)
        }
        tap("Harry Potter game");label("Save and return to notes");tap("Save and return to notes")
        label("Filter · 1");label("Sort notes: Title A–Z")
        main { controller.useRuntime(null,false);controller.updateTag(controller.ui.value.catalog.single { it.name=="Harry Potter" }.copy(loose=false)) }
        withTimeout(5000) {
            while(NoteStore(context).use { store -> store.load().second.single { it.name=="Harry Potter" }.loose }) delay(80)
        }
        check(context.getSharedPreferences("notes_overview",0).getString("sort","")=="TITLE")
        capture("retained")
    } catch(error:Throwable) {
        capture("failure")
        File(output,"failure.txt").writeText(nodes().joinToString("\n") { "${it.text} | ${it.contentDescription}" })
        throw error
    } finally { main { controller.close();activity?.finish() };scope.cancel();engine.release() }
}
