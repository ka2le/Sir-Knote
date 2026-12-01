package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticsLedgerTest {
    private var now = 0L
    private fun ledger(saved: String? = null) = DiagnosticsLedger({ now }, { 1_000_000 + now }, saved)

    @Test fun queueTimeIsSeparateAndBackgroundTransitionsSplitActiveWork() {
        val ledger = ledger()
        ledger.foreground(true)
        val span = ledger.begin("Note tagging", "changed note", "local")!!
        now = 40; span.executing()
        now = 100; ledger.foreground(false)
        now = 190; ledger.foreground(true)
        now = 230; span.tokens(100, 12); span.finish()
        val e = ledger.snapshot().recent.single()
        assertEquals(40L, e.waitMs); assertEquals(190L, e.workMs); assertEquals(90L, e.backgroundMs)
        assertEquals(100L, e.input); assertEquals(12L, e.output)
        assertEquals(140L, ledger.snapshot().foregroundMs); assertEquals(90L, ledger.snapshot().backgroundMs)
    }

    @Test fun queuedCancellationDoesNotCountAsExecution() {
        val ledger = ledger()
        val span = ledger.begin("Chat reply", "request")!!
        now = 500; span.finish("cancelled"); span.finish("failed")
        val t = ledger.snapshot().totals.single()
        assertEquals(1L, t.calls); assertEquals(1L, t.cancelled); assertEquals(0L, t.workMs); assertEquals(500L, t.waitMs)
    }

    @Test fun pauseClosesSpansAndLateCompletionsCannotPolluteResumedCapture() {
        val ledger = ledger()
        val old = ledger.begin("Shopping sort", "preparation")!!
        old.executing(); now = 30; ledger.recording(false)
        assertNull(ledger.begin("Chat reply", "request"))
        now = 80; ledger.recording(true); old.finish()
        val fresh = ledger.begin("Chat reply", "request")!!
        fresh.executing(); now = 100; fresh.finish()
        assertEquals(50L, ledger.snapshot().backgroundMs)
        assertEquals(listOf("paused", "complete"), ledger.snapshot().recent.map { it.outcome })
    }

    @Test fun resetIgnoresOutstandingJobsAndKeepsRecordingPreference() {
        val ledger = ledger()
        val old = ledger.begin("Page prefill", "open")!!
        old.executing(); now = 10; ledger.reset(); now = 50; old.finish()
        assertTrue(ledger.snapshot().totals.isEmpty()); assertTrue(ledger.snapshot().running.isEmpty())
        assertEquals(40L, ledger.snapshot().backgroundMs)
        ledger.recording(false); ledger.reset()
        assertFalse(ledger.snapshot().recording)
    }

    @Test fun restoreRetainsTotalsButExcludesDeadProcessTimeAndClosesInterruptedJobs() {
        val ledger = ledger()
        val done = ledger.begin("Chat reply", "request", "local")!!
        done.executing(); now = 20; done.finish()
        val unfinished = ledger.begin("Note tagging", "backlog")!!
        unfinished.executing(); now = 35
        val saved = ledger.encode()
        now = 5000
        val restored = ledger(saved)
        val s = restored.snapshot()
        assertEquals(35L, s.backgroundMs); assertTrue(s.running.isEmpty())
        assertEquals(1L, s.totals.first { it.category == "Note tagging" }.interrupted)
        assertEquals(15L, s.totals.first { it.category == "Note tagging" }.workMs)
        assertEquals(2, s.recent.size)
        assertEquals(s.totals, ledger(restored.encode()).snapshot().totals)
    }

    @Test fun evictionKeepsCumulativeCountsAndNetworkMetadata() {
        val ledger = ledger()
        repeat(200) {
            val span = ledger.begin("Keep sync", "foreground")!!
            span.executing()
            span.http(JSONObject().put("calls", 2).put("duration_ms", 11).put("sent", 4).put("received", 20))
            now++; span.finish()
        }
        val s = ledger.snapshot()
        assertEquals(160, s.recent.size); assertEquals(200L, s.totals.single().calls)
        assertEquals(400L, s.totals.single().httpCalls); assertEquals(2200L, s.totals.single().httpMs)
        assertEquals(4000L, s.totals.single().received)
        assertEquals(s.totals, ledger(ledger.encode()).snapshot().totals)
    }

    @Test fun concurrentCompletionsKeepAllCallsAndUniqueIds() {
        val ledger = ledger()
        val workers = List(4) { Thread { repeat(60) { ledger.begin("Autocomplete", "typing")!!.apply { executing(); finish() } } } }
        workers.forEach(Thread::start); workers.forEach(Thread::join)
        val s = ledger.snapshot()
        assertEquals(240L, s.totals.single().calls)
        assertEquals(160, s.recent.map { it.id }.toSet().size); assertTrue(s.running.isEmpty())
    }
}
