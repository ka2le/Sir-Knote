package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class OneSendTest {
    private fun people(n: Int) = List(n) { SendPerson("p$it", "Person $it") }
    private fun split(n: Int, vararg amounts: Pair<Int, String>): SendSplit {
        val people = people(n)
        return SendSplit(people = people, expenses = amounts.map { (payer, amount) -> SendExpense(amount = amount, payer = people[payer].id) })
    }
    private fun rejects(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }

    @Test fun pizzaCountsIndividualsThenCombinesCouple() {
        val s = split(5, 0 to "100").let { it.copy(people = it.people.mapIndexed { i, p -> if (i in 1..2) p.copy(group = "couple") else p }) }
        val plan = settleOneSend(s)
        assertEquals(3, plan.payments.size)
        assertEquals(listOf(2000L, 2000L, 4000L), plan.payments.map { it.amount }.sorted())
        assertEquals(-4000L, plan.units.first { it.members.size == 2 }.balance)
        assertTrue(plan.minimum)
    }

    @Test fun sevenPeoplePayOnceWithoutMakingCreditorsPay() {
        val plan = settleOneSend(split(7, 0 to "1000", 1 to "400"))
        assertEquals(5, plan.payments.size)
        assertTrue(plan.payments.all { it.amount == 20000L })
        assertEquals(4, plan.payments.count { it.to == "p:p0" })
        assertEquals(1, plan.payments.count { it.to == "p:p1" })
        assertTrue(plan.payments.none { it.from in listOf("p:p0", "p:p1") })
    }

    @Test fun subsetMayIncludeOnlyOnePartnerAndPayerMayBeOutsideIt() {
        val p = people(4).mapIndexed { i, person -> if (i < 2) person.copy(group = "g") else person }
        val s = SendSplit(people = p, expenses = listOf(SendExpense(amount = "90", payer = "p3", everyone = false, members = setOf("p0", "p2"))))
        val plan = settleOneSend(s)
        assertEquals(4500L, plan.units.first { it.members.size == 2 }.share)
        assertEquals(2, plan.payments.size)
        assertEquals(9000L, plan.amount)
    }

    @Test fun forwardingIsOrderedAndPaidTallyPersistsAndCanBeUndone() {
        // P0 paid 160, P1 paid 140; everyone owes 100: credits 60/40, debt 100.
        val s = split(3, 0 to "160", 1 to "140")
        val plan = settleOneSend(s)
        assertEquals(2, plan.payments.size)
        assertTrue(plan.minimum)
        var marked = s.copy(plan = plan)
        val first = plan.payments.first(); val last = plan.payments.last()
        assertEquals(first.to, last.from)
        rejects { marked.markPaid(last.key) }
        marked = marked.markPaid(first.key)
        assertEquals(1, plan.remaining(marked.paid).size)
        assertEquals(last.amount, plan.remaining(marked.paid).sumOf { it.amount })
        rejects { marked.financialEdit { it.copy(expenses = emptyList()) } }
        marked = marked.markPaid(last.key)
        assertEquals(0, plan.remaining(marked.paid).size)
        rejects { marked.markPaid(first.key) }
        assertEquals(marked, decodeSend(JSONObject(marked.encodeSend().toString())))
        assertTrue(plan.report(marked).contains("[Paid]"))
        marked = marked.markPaid(last.key).markPaid(first.key)
        assertFalse(marked.locked)
        assertNull(marked.financialEdit { it }.plan)
    }

    @Test fun groupingOffsetsBothPaymentsAndSharesAndEvenUnitsDoNothing() {
        val s = split(4, 0 to "80", 2 to "40").let { it.copy(people = it.people.mapIndexed { i, p -> if (i < 2) p.copy(group = "g") else p }) }
        val plan = settleOneSend(s)
        val couple = plan.units.first { it.members.size == 2 }
        assertEquals(8000L, couple.paid); assertEquals(6000L, couple.share)
        assertEquals(2000L, couple.balance)
        val even = settleOneSend(split(2, 0 to "10", 1 to "10"))
        assertTrue(even.payments.isEmpty()); assertTrue(even.minimum)
    }

    @Test fun roundingIsExactAndStableThroughRenamingAndLinking() {
        val s = split(3, 0 to "0.01", 1 to "10.00")
        val units = sendUnits(s)
        assertEquals(1001L, units.sumOf { it.share })
        assertEquals(units.map { it.balance }, sendUnits(s.copy(people = s.people.map { it.copy(name = "Renamed ${it.id}") })).map { it.balance })
        assertEquals(0L, units.sumOf { it.balance })
        verifySendPlan(settleOneSend(s))
    }

    @Test fun invalidDraftsSurviveStorageAndGiveActionableErrors() {
        val draft = split(2, 0 to "")
        val s = draft.copy(editing = draft.expenses.single().id, settle = true, updated = 1_700_000_000_000L)
        assertEquals(s, decodeSend(s.encodeSend()))
        assertTrue(runCatching { settleOneSend(s) }.exceptionOrNull()!!.message!!.contains("Expense 1"))
        rejects { settleOneSend(s.copy(expenses = listOf(s.expenses.first().copy(amount = "10", payer = null)))) }
        rejects { settleOneSend(s.copy(expenses = listOf(s.expenses.first().copy(amount = "10", everyone = false)))) }
        listOf("-1", "0", "1.234", "1e5", "NaN", "1,000.00", "1000000000000").forEach { assertNull(sendMinor(it)) }
        assertEquals(1234L, sendMinor("12,34")); assertEquals(1L, sendMinor("0.01"))
    }

    @Test fun exactOptimizerMatchesIndependentPartitionSearchOnRandomInputs() {
        val random = Random(1701)
        repeat(160) {
            val n = random.nextInt(2, 9)
            val p = people(n)
            val s = SendSplit(people = p, expenses = List(random.nextInt(1, 8)) {
                SendExpense(amount = "${random.nextInt(1, 60)}.${random.nextInt(10, 99)}", payer = p.random(random).id,
                    everyone = false, members = p.shuffled(random).take(random.nextInt(1, n + 1)).map { it.id }.toSet())
            })
            val plan = settleOneSend(s)
            verifySendPlan(plan)
            val b = plan.units.map { it.balance }.filter { it != 0L }
            fun components(ids: List<Int>): Int {
                if (ids.isEmpty()) return 0
                var best = 0
                for (mask in 1 until (1 shl ids.size)) {
                    if (mask and 1 == 0) continue
                    val selected = ids.indices.filter { mask and (1 shl it) != 0 }.map { ids[it] }
                    if (selected.sumOf { b[it] } == 0L) best = maxOf(best, 1 + components(ids - selected.toSet()))
                }
                return best
            }
            assertEquals(b.size - components(b.indices.toList()), plan.payments.size)
            assertTrue(plan.minimum)
        }
    }

    @Test fun largeFallbackStillBalancesAndNeverSendsTwice() {
        val p = people(30)
        val s = SendSplit(people = p, expenses = List(10) { i -> SendExpense(amount = "${37 + i * 11}.13", payer = p[i].id) })
        val plan = settleOneSend(s)
        verifySendPlan(plan)
        assertTrue(plan.payments.size <= 29)
        assertEquals(plan.payments.size, plan.payments.map { it.from }.distinct().size)
    }

    @Test fun linkedPeopleAreListedTogetherAndDraggingJoinsTheTargetsParty() {
        val s = SendSplit(people = people(5))
        // Drag P4 onto P1: P4 is shown straight after P1.
        val linked = s.link("p4", "p1")
        assertEquals(listOf("p0", "p1", "p4", "p2", "p3"), linked.ordered().map { it.id })
        assertEquals(linked.people.first { it.id == "p1" }.group, linked.people.first { it.id == "p4" }.group)
        // Dragging P2 onto P4 joins the existing party rather than splitting it.
        val three = linked.link("p2", "p4")
        assertEquals(3, three.people.count { it.group != null && it.group == three.people[1].group })
        assertEquals(listOf("P0", "P1 + P2 + P4", "P3"), three.copy(people = three.people.map { it.copy(name = it.name.replace("Person ", "P")) }).partyNames())
        // Moving P1 to P3 leaves P2 + P4 together; unlinking one of a pair dissolves the pair.
        val moved = three.link("p1", "p3")
        assertEquals(moved.people.first { it.id == "p2" }.group, moved.people.first { it.id == "p4" }.group)
        assertEquals(moved.people.first { it.id == "p1" }.group, moved.people.first { it.id == "p3" }.group)
        val single = moved.unlink("p1")
        assertTrue(single.people.filter { it.id in setOf("p1", "p3") }.all { it.group == null })
        assertEquals(single, single.link("p2", "p4"))
        assertEquals(single, single.link("p0", "p0"))
    }

    @Test fun copyGroupKeepsPeopleAndLinksButNoMoney() {
        val s = split(3, 0 to "30").link("p2", "p1").let { it.copy(title = "Trip", currency = "EUR", plan = settleOneSend(it)) }
        val copy = s.copyGroup(now = 5L)
        assertEquals(listOf("Person 0", "Person 1", "Person 2"), copy.people.map { it.name })
        assertTrue(copy.expenses.isEmpty()); assertNull(copy.plan); assertTrue(copy.paid.isEmpty())
        assertEquals("Trip", copy.title); assertEquals("EUR", copy.currency); assertEquals(5L, copy.updated)
        assertNotEquals(s.id, copy.id)
        assertTrue(copy.people.none { p -> s.people.any { it.id == p.id } })
        assertEquals(copy.people[1].group, copy.people[2].group); assertNotNull(copy.people[1].group)
        assertNotEquals(s.people[1].group, copy.people[1].group)
        assertNull(copy.people[0].group)
    }

    @Test fun linkedChargesFollowAllPartyNamesOnceAndKeepTheirPayers() {
        val s = split(4, 0 to "20", 2 to "30", 1 to "10").link("p2", "p0")
        val first = s.expenses[0]
        val second = s.expenses[1]
        val rows = sendRows(s.copy(editing = first.id))
        assertEquals(listOf("header", "person:p0", "person:p2", "expense:${first.id}", "share:${first.id}",
            "expense:${second.id}", "gap:p1", "person:p1", "expense:${s.expenses[2].id}", "gap:p3", "person:p3", "add"), rows.map { it.key })
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        assertEquals(listOf("p0", "p2", "p1"), rows.filterIsInstance<SendRow.Expense>().map { it.owner })
        assertEquals(6000L, s.total)
        val restored = decodeSend(s.encodeSend()).unlink("p2")
        assertEquals(s.expenses, restored.expenses)
        val unlinkedRows = sendRows(restored)
        restored.people.forEach { person ->
            val index = unlinkedRows.indexOfFirst { it.key == "person:${person.id}" }
            assertEquals(restored.paidBy(person.id), unlinkedRows.drop(index + 1).takeWhile { it is SendRow.Expense }
                .filterIsInstance<SendRow.Expense>().map { it.expense })
        }
    }

    @Test fun sharedChargeListHandlesThreeMembersMovingAndOrphanedCharges() {
        val orphan = SendExpense(amount = "5")
        val s = split(5, 0 to "20", 2 to "30", 4 to "40").let { it.copy(expenses = it.expenses + orphan) }
            .link("p2", "p0").link("p4", "p0")
        fun charges(split: SendSplit) = sendRows(split).filterIsInstance<SendRow.Expense>().map { it.expense }
        assertEquals(s.expenses, charges(s))
        val moved = s.link("p2", "p1")
        assertEquals(listOf(s.expenses[0], s.expenses[2], s.expenses[1], orphan), charges(moved))
        assertEquals(s.expenses, moved.expenses)
        assertEquals(9500L, moved.total)
        assertNull(sendRows(moved).filterIsInstance<SendRow.Expense>().last().owner)
    }

    @Test fun overviewStatusCountsSendersLeftAndCompletion() {
        assertEquals(SendStatus(null, false), SendSplit(people = people(3)).status())
        assertEquals(SendStatus(null, false), split(2, 0 to "").status())
        val s = split(3, 0 to "160", 1 to "140")
        assertEquals(SendStatus(2, false), s.status())
        val plan = settleOneSend(s)
        val first = s.copy(plan = plan).markPaid(plan.payments.first().key)
        assertEquals(SendStatus(1, false), first.status())
        assertEquals(SendStatus(0, true), first.markPaid(plan.payments.last().key).status())
        assertEquals(SendStatus(0, true), split(2, 0 to "10", 1 to "10").status())
    }

    @Test fun renamingAfterSettleUsesCurrentNamesInTheSummary() {
        val s = split(2, 0 to "20").let { it.copy(plan = settleOneSend(it)) }
        val renamed = s.copy(people = s.people.map { if (it.id == "p1") it.copy(name = "Robin") else it })
        val report = renamed.plan!!.report(renamed)
        assertTrue(report.contains("Robin → Person 0"))
        assertFalse(report.contains("Person 1"))
    }

    @Test fun addingPeopleAfterSettleExpandsEveryoneButPreservesSelectedSubsets() {
        val original = split(3, 0 to "100").let { it.copy(expenses = it.expenses +
            SendExpense(amount = "20", payer = "p0", everyone = false, members = setOf("p0", "p1"))) }
            .let { it.copy(settle = true, plan = settleOneSend(it)) }
        val added = original.financialEdit { it.copy(people = it.people + SendPerson("p3", "New person")) }
        assertTrue(added.settle)
        assertNull(added.plan)
        assertEquals(original.expenses, added.expenses)
        val plan = settleOneSend(added)
        assertEquals(listOf(3500L, 3500L, 2500L, 2500L), plan.units.map { it.share })
        assertEquals(8500L, plan.amount)
        val saved = added.copy(plan = plan)
        assertEquals(saved, decodeSend(JSONObject(saved.encodeSend().toString())))
    }

    @Test fun earlierTabsAndEditorsMigrateToTheSingleList() {
        val s = split(2, 0 to "10")
        val old = s.encodeSend().apply { remove("settle"); remove("editing"); remove("updated"); put("tab", 2); put("editor", "expense:${s.expenses[0].id}") }
        val migrated = decodeSend(JSONObject(old.toString()))
        assertTrue(migrated.settle); assertEquals(s.expenses[0].id, migrated.editing); assertEquals(0L, migrated.updated)
        val people = s.encodeSend().apply { remove("settle"); remove("editing"); put("tab", 0); put("editor", "person:p0") }
        decodeSend(people).let { assertFalse(it.settle); assertNull(it.editing) }
    }
}
