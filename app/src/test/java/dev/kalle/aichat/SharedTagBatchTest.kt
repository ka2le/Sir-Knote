package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SharedTagBatchTest {
    private val a=Note(id="a",checklist=false,body="Blund needs a better Undo button",revision=1)
    private val b=Note(id="b",checklist=true,title="Blund improvements",items=listOf(CheckItem(text="Add a sleep timer")),revision=2)
    private val c=Note(id="c",checklist=false,body="Bake a loaf of bread",revision=3)
    private fun suggestions(proof: String)=parseNoteSuggestions("""{"tags":["App"],"new_tags":["Blund"],"evidence":$proof,"summary":"Blund · Improve Undo button"}""",starterTags)

    @Test fun everyRequestIsABatchAndKeepsTargetAndSummarySeparate() {
        val batch=tagBatch(a,listOf(a,b,c))
        val request=JSONObject(batch.prompt())
        assertEquals("n1",request.getString("target_id"))
        assertEquals(3,request.getJSONArray("notes").length())
        assertFalse(request.has("note"))
        assertEquals("Blund needs a better Undo button",request.getJSONArray("notes").getJSONObject(0).getString("text"))
        assertEquals(1,JSONObject(tagPrompt(a)).getJSONArray("notes").length())
    }
    @Test fun oneOffNamesDuplicateIdsAndInventedIdsDoNotCreateTags() {
        val batch=tagBatch(a,listOf(a,b))
        for(proof in listOf("[]","""[{"tag":"Blund","note_ids":["n1"]}]""",
            """[{"tag":"Blund","note_ids":["n1","n1"]}]""",
            """[{"tag":"Blund","note_ids":["n1","future-note"]}]""")) {
            assertTrue(batch.themes(suggestions(proof),listOf(a,b)) { true }.isEmpty())
        }
        val lone=tagBatch(a,listOf(a))
        assertTrue(lone.themes(suggestions("""[{"tag":"Blund","note_ids":["n1","n2"]}]"""),listOf(a)) { true }.isEmpty())
    }
    @Test fun commonThemeCarriesBothExactSnapshots() {
        val batch=tagBatch(a,listOf(a,b,c))
        val proof="""[{"tag":"Blund","note_ids":["n1","n2"]},{"tag":"App","note_ids":["n1","n2"]}]"""
        val themes=batch.themes(suggestions(proof),listOf(a,b,c)) { true }
        assertEquals(setOf("Blund","App"),themes.map { it.name }.toSet())
        assertTrue(themes.all { it.notes.map { n->n.id }.toSet()==setOf("a","b") })
    }
    @Test fun changedDeletedOrManuallyTaggedPeersCannotSupportANewTheme() {
        val batch=tagBatch(a,listOf(a,b))
        val reply=suggestions("""[{"tag":"Blund","note_ids":["n1","n2"]}]""")
        for(live in listOf(listOf(a),listOf(a,b.copy(revision=3)),listOf(a,b.copy(tags=setOf("Work"))),listOf(a,b.copy(listKind="shopping")))) {
            assertTrue(batch.themes(reply,live) { true }.isEmpty())
        }
        assertTrue(batch.themes(reply,listOf(a,b)) { it.id=="a" }.isEmpty())
        val known=b.copy(tags=setOf("Blund"))
        val knownBatch=tagBatch(a,listOf(a,known))
        assertEquals(1,knownBatch.themes(reply,listOf(a,known)) { it.id=="a" }.size)
    }
    @Test fun emptyAutomaticResultsAreDistinctFromExplicitManualEmptyChoices() {
        val auto=a.copy(taggedRevision=1,autoTagEmpty=true)
        assertEquals(auto,decodeNote(auto.id,auto.encode()))
        val batch=tagBatch(auto,listOf(auto,b))
        val reply=suggestions("""[{"tag":"Blund","note_ids":["n1","n2"]}]""")
        assertEquals(1,batch.themes(reply,listOf(auto,b)) { true }.size)
        assertTrue(batch.themes(reply,listOf(auto.copy(autoTagEmpty=false),b)) { true }.isEmpty())
        val legacy=JSONObject(auto.encode()).apply { remove("autoTagEmpty") }
        assertFalse(decodeNote(auto.id,legacy.toString()).autoTagEmpty)
    }
    @Test fun summaryLikeNewLabelsAndProofNotIncludingTheTargetAreRejected() {
        val batch=tagBatch(a,listOf(a,b,c))
        val long=NoteSuggestions(emptySet(),"Blund · Improve Undo button",setOf("Move Undo beside navigation buttons"),
            listOf(TagEvidence("Move Undo beside navigation buttons",setOf("n1","n2"))))
        assertTrue(batch.themes(long,listOf(a,b,c)) { true }.isEmpty())
        val wrong=suggestions("""[{"tag":"Blund","note_ids":["n2","n3"]}]""")
        assertTrue(batch.themes(wrong,listOf(a,b,c)) { true }.isEmpty())
    }
    @Test fun referenceNotesAreBackgroundOnlyUnlessTheyAreTheTarget() {
        val attached = b.copy(alwaysContext = true)
        assertEquals(listOf(a), tagBatch(a, listOf(a, attached)).notes)
        assertEquals(listOf(attached, a), tagBatch(attached, listOf(a, attached)).notes)
        val templates = PromptTemplate.entries.associateWith { it.system }
        val rendered = prepareSystemPrompt(PromptMode.TAGS, templates, listOf(a, attached), exclude = attached.id)
        assertEquals("[]", rendered.text.drop(rendered.prefixEnd))
        val reply = suggestions("""[{"tag":"Blund","note_ids":["n1","n2"]}]""")
        val pending = tagBatch(a, listOf(a, b))
        assertTrue(pending.themes(reply, listOf(a, attached)) { true }.isEmpty())
    }
    @Test fun batchesAreBoundedAndExcludeSpecialListsAndPromptNotes() {
        val peers=(1..80).map { b.copy(id="p$it",updated=it.toLong()) }
        val batch=tagBatch(a,peers+listOf(c.copy(id="shopping",checklist=true,listKind="shopping"),a.copy(id="prompt",promptTemplate=PromptTemplate.CHAT)))
        assertEquals(24,batch.notes.size)
        assertEquals(a,batch.notes.first())
        assertTrue(batch.notes.none { it.id in setOf("shopping","prompt") })
        val request=JSONObject(batch.prompt(2400))
        assertEquals(24,request.getJSONArray("notes").length())
    }
    @Test fun customPromptsReceiveTheSharedThemeContractAndGrammarKnowsBatchIds() {
        val templates=PromptTemplate.entries.associateWith { it.system }+(PromptTemplate.TAGS to "{{shared}}\nKeep my tone.\n{{tag_catalog}}")
        val prompt=assembleSystemPrompt(PromptMode.TAGS,templates,emptyList())
        assertTrue(prompt.contains("Keep my tone.")); assertTrue(prompt.contains("at least two")); assertTrue(prompt.contains("evidence"))
        assertFalse(PromptTemplate.TAGS.system.contains("does not need multiple matches"))
        val grammar=noteSuggestionsGrammar(starterTags,listOf("n1","n2"))
        assertTrue(grammar.contains("evidence ::=")); assertTrue(grammar.contains("\\\"n1\\\"")); assertFalse(grammar.contains("\\\"n3\\\""))
    }
}
