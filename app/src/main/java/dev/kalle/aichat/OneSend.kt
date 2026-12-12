package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.util.UUID

internal data class SendPerson(val id: String = UUID.randomUUID().toString(), val name: String = "", val group: String? = null)
internal data class SendExpense(
    val id: String = UUID.randomUUID().toString(), val title: String = "", val amount: String = "",
    val payer: String? = null, val everyone: Boolean = true, val members: Set<String> = emptySet(),
)
internal data class SendUnit(val id: String, val names: String, val members: List<String>, val paid: Long, val share: Long) {
    val balance get() = paid - share
}
internal data class SendPayment(val from: String, val to: String, val amount: Long) {
    val key get() = "$from>$to:$amount"
}
internal data class SendPlan(val units: List<SendUnit>, val payments: List<SendPayment>, val minimum: Boolean) {
    val amount get() = payments.sumOf { it.amount }
    fun remaining(paid: Set<String>) = payments.filter { it.key !in paid }
    fun name(id: String) = units.first { it.id == id }.names
    fun waitingFor(payment: SendPayment, paid: Set<String>) = payments.filter { it.to == payment.from && it.key !in paid }
    fun unit(id: String) = units.first { it.id == id }
    fun report(split: SendSplit): String = buildString {
        fun label(id: String) = split.unitName(unit(id))
        appendLine("OneSend · ${split.title.ifBlank { "Untitled split".ui() }}")
        val left = remaining(split.paid)
        appendLine(ui("@1/@2 payments left · @3 left to send", left.size, payments.size, sendMoney(left.sumOf { it.amount }, split.currency)))
        appendLine(if (minimum) "Minimum payments".ui() else "Best found".ui())
        payments.forEachIndexed { index, p ->
            appendLine("${index + 1}. ${if (p.key in split.paid) "[Paid]".ui() else "[ ]"} ${label(p.from)} → ${label(p.to)}: ${sendMoney(p.amount, split.currency)}")
            val before = payments.filter { it.to == p.from }
            if (before.isNotEmpty()) appendLine(ui("   Receive from @1 first.", before.joinToString { label(it.from) }))
        }
    }.trim()
}
internal data class SendSplit(
    val id: String = UUID.randomUUID().toString(), val title: String = "", val currency: String = "kr",
    val people: List<SendPerson> = emptyList(), val expenses: List<SendExpense> = emptyList(),
    val plan: SendPlan? = null, val paid: Set<String> = emptySet(),
    /** Settlement rows are shown inline under each person. */
    val settle: Boolean = false,
    /** The expense whose payer/share panel is open. */
    val editing: String? = null,
    val updated: Long = 0L,
) {
    val locked get() = paid.isNotEmpty()
    val total get() = expenses.sumOf { sendMinor(it.amount) ?: 0L }
}

/** People in list order, with linked people pulled together at the first member's position. */
internal fun SendSplit.ordered(): List<SendPerson> {
    val seen = HashSet<String>()
    return people.flatMap { person ->
        if (person.id in seen) emptyList()
        else (if (person.group == null) listOf(person) else people.filter { it.group == person.group }).onEach { seen += it.id }
    }
}
internal fun SendSplit.partners(person: SendPerson) = people.filter { person.group != null && it.group == person.group && it.id != person.id }
internal fun SendSplit.paidBy(id: String) = expenses.filter { it.payer == id }
internal fun SendSplit.orphans() = expenses.filter { e -> people.none { it.id == e.payer } }
internal fun SendSplit.personName(id: String) = people.find { it.id == id }?.name?.trim()?.ifBlank { null } ?: "Unnamed person".ui()
/** Current names for a settlement unit, so renaming after Settle never shows stale labels. */
internal fun SendSplit.unitName(unit: SendUnit) =
    unit.members.mapNotNull { id -> people.find { it.id == id }?.name?.trim()?.ifBlank { null } }.joinToString(" + ").ifBlank { unit.names }
/** Display groups: each person, or linked people joined with +. */
internal fun SendSplit.partyNames(): List<String> = ordered().groupBy { it.group ?: it.id }.values
    .map { party -> party.joinToString(" + ") { it.name.trim().ifBlank { "Unnamed".ui() } } }

/** The dragged person joins the target's party. Groups left with one member dissolve. */
internal fun SendSplit.link(source: String, target: String): SendSplit {
    val to = people.find { it.id == target } ?: return this
    val from = people.find { it.id == source } ?: return this
    if (source == target || (from.group != null && from.group == to.group)) return this
    val group = to.group ?: UUID.randomUUID().toString()
    return copy(people = people.map { if (it.id == source || it.id == target) it.copy(group = group) else it }).dropLoneGroups()
}
internal fun SendSplit.unlink(id: String) = copy(people = people.map { if (it.id == id) it.copy(group = null) else it }).dropLoneGroups()
private fun SendSplit.dropLoneGroups(): SendSplit {
    val counts = people.groupingBy { it.group }.eachCount()
    return copy(people = people.map { if (it.group != null && counts[it.group] == 1) it.copy(group = null) else it })
}

/** Same people and links, fresh identifiers, nothing spent yet. */
internal fun SendSplit.copyGroup(now: Long = System.currentTimeMillis()): SendSplit {
    val groups = people.mapNotNull { it.group }.distinct().associateWith { UUID.randomUUID().toString() }
    return SendSplit(title = title, currency = currency, updated = now,
        people = people.map { SendPerson(name = it.name, group = it.group?.let(groups::getValue)) })
}

/** Overview status. [left] counts senders still to pay; null when the split cannot be settled yet. */
internal data class SendStatus(val left: Int?, val complete: Boolean)
internal fun SendSplit.status(): SendStatus {
    if (expenses.isEmpty()) return SendStatus(null, false)
    val current = plan ?: runCatching { settleOneSend(this) }.getOrNull() ?: return SendStatus(null, false)
    val left = current.remaining(paid).size
    return SendStatus(left, left == 0)
}

internal fun sendMinor(text: String): Long? {
    val normalized = text.trim().replace(',', '.')
    if (!Regex("[0-9]{1,12}(\\.[0-9]{1,2})?").matches(normalized)) return null
    return runCatching { BigDecimal(normalized).movePointRight(2).longValueExact().takeIf { it > 0 } }.getOrNull()
}
internal fun sendCurrency(currency: String) = currency.trim().let {
    if (it.isBlank() || it.equals("SEK", true) || it.equals("kr", true)) "kr" else it
}
internal fun sendMoney(amount: Long, currency: String) = "${BigDecimal.valueOf(amount, 2).toPlainString().decimalDisplay()} ${sendCurrency(currency)}"

internal fun sendUnits(split: SendSplit): List<SendUnit> {
    require(split.people.size >= 2) { "Add at least two people." }
    require(split.people.all { it.name.isNotBlank() }) { "Give every person a name in People." }
    require(split.people.map { it.id }.distinct().size == split.people.size) { "People contain duplicate identifiers." }
    require(split.expenses.isNotEmpty()) { "Add an expense first." }
    val ids = split.people.map { it.id }.toSet()
    val paid = ids.associateWith { 0L }.toMutableMap()
    val fractions = ids.associateWith { BigInteger.ZERO to BigInteger.ONE }.toMutableMap()
    var total = 0L
    split.expenses.forEachIndexed { index, e ->
        val label = e.title.ifBlank { ui("Expense @1", index + 1) }
        val amount = requireNotNull(sendMinor(e.amount)) { "$label: enter a positive amount with up to two decimals." }
        total = Math.addExact(total, amount)
        require(total <= 9_000_000_000_000L) { "The split total is too large." }
        require(e.payer in ids) { "$label: choose who paid." }
        val members = if (e.everyone) ids else e.members
        require(members.isNotEmpty() && ids.containsAll(members)) { "$label: select the people sharing this expense." }
        paid[e.payer!!] = paid.getValue(e.payer) + amount
        members.forEach { id ->
            val (numerator, denominator) = fractions.getValue(id)
            val count = BigInteger.valueOf(members.size.toLong())
            val nextNumerator = numerator * count + BigInteger.valueOf(amount) * denominator
            val nextDenominator = denominator * count
            val gcd = nextNumerator.gcd(nextDenominator)
            fractions[id] = nextNumerator / gcd to nextDenominator / gcd
        }
    }
    // Combine exact fractional shares before rounding. E.g. 1000/7 + 400/7 is
    // exactly 200 each, rather than reassigning the same remainder cents twice.
    val shares = fractions.mapValues { (_, f) -> (f.first / f.second).longValueExact() }.toMutableMap()
    val ranked = ids.sortedWith { a, b ->
        val x = fractions.getValue(a); val y = fractions.getValue(b)
        val comparison = ((y.first % y.second) * x.second).compareTo((x.first % x.second) * y.second)
        if (comparison != 0) comparison else a.compareTo(b)
    }
    repeat((total - shares.values.sum()).toInt()) { i -> shares[ranked[i]] = shares.getValue(ranked[i]) + 1 }
    return split.people.groupBy { it.group?.let { group -> "g:$group" } ?: "p:${it.id}" }.map { (id, people) ->
        SendUnit(id, people.joinToString(" + ") { it.name.trim() }, people.map { it.id },
            people.sumOf { paid.getValue(it.id) }, people.sumOf { shares.getValue(it.id) })
    }
}

/** Pure, deterministic settlement. All search paths obey one outgoing transfer per unit. */
internal fun settleOneSend(split: SendSplit): SendPlan {
    val units = sendUnits(split)
    val active = units.filter { it.balance != 0L }
    if (active.isEmpty()) return SendPlan(units, emptyList(), true)
    require(active.sumOf { it.balance } == 0L)
    val direct = directSend(active)
    if (direct != null) return SendPlan(units, direct, true).also(::verifySendPlan)
    val exact = active.size <= 18
    val groups = if (exact) zeroSumGroups(active) else listOf(active)
    val payments = groups.flatMap { group ->
        val options = listOf(routeSend(group, false), routeSend(group, true))
        options.minWith(compareBy<List<SendPayment>> { it.size }.thenBy { rows ->
            rows.filter { p -> group.first { it.id == p.from }.balance > 0 }.sumOf { it.amount }
        })
    }
    val lowerBound = maxOf(active.count { it.balance < 0 }, active.count { it.balance > 0 })
    return SendPlan(units, payments, exact || payments.size == lowerBound).also(::verifySendPlan)
}

private fun directSend(units: List<SendUnit>): List<SendPayment>? {
    val debtors = units.filter { it.balance < 0 }.sortedBy { it.balance }
    val creditors = units.filter { it.balance > 0 }.sortedByDescending { it.balance }
    if (debtors.size < creditors.size || debtors.size > 80) return null
    val left = creditors.map { it.balance }.toLongArray()
    val result = mutableListOf<SendPayment>()
    var visits = 0
    fun search(i: Int): Boolean {
        if (++visits > 30_000) return false
        if (i == debtors.size) return true
        val amount = -debtors[i].balance
        val seen = mutableSetOf<Long>()
        for (j in left.indices.sortedBy { if (left[it] == amount) Long.MIN_VALUE else left[it] }) {
            if (left[j] < amount || !seen.add(left[j])) continue
            left[j] -= amount; result += SendPayment(debtors[i].id, creditors[j].id, amount)
            if (search(i + 1)) return true
            result.removeAt(result.lastIndex); left[j] += amount
        }
        return false
    }
    return if (search(0)) result.toList() else null
}

// Maximize disjoint zero-sum sets. Each set needs n-1 edges; the recurrence considers
// all possible prefix orders in O(n * 2^n), rather than enumerating whole partitions.
private fun zeroSumGroups(units: List<SendUnit>): List<List<SendUnit>> {
    val size = 1 shl units.size
    val sums = LongArray(size)
    val score = IntArray(size)
    val choice = IntArray(size)
    for (mask in 1 until size) {
        val bit = mask and -mask
        sums[mask] = sums[mask xor bit] + units[Integer.numberOfTrailingZeros(bit)].balance
        var rest = mask
        var best = -1
        while (rest != 0) {
            val candidate = rest and -rest
            val value = score[mask xor candidate]
            if (value > best) { best = value; choice[mask] = candidate }
            rest = rest xor candidate
        }
        score[mask] = best + if (sums[mask] == 0L) 1 else 0
    }
    val order = mutableListOf<SendUnit>()
    var mask = size - 1
    while (mask != 0) {
        val bit = choice[mask]; order += units[Integer.numberOfTrailingZeros(bit)]; mask = mask xor bit
    }
    order.reverse()
    val groups = mutableListOf<List<SendUnit>>()
    var current = mutableListOf<SendUnit>()
    var balance = 0L
    order.forEach { unit ->
        current += unit; balance += unit.balance
        if (balance == 0L) { groups += current.toList(); current = mutableListOf() }
    }
    check(current.isEmpty())
    return groups
}

private fun routeSend(units: List<SendUnit>, ascending: Boolean): List<SendPayment> {
    val donors = units.filter { it.balance < 0 }.map { it.id to -it.balance }.toMutableList()
    val creditors = units.filter { it.balance > 0 }.let { if (ascending) it.sortedBy { u -> u.balance } else it.sortedByDescending { u -> u.balance } }
    val result = mutableListOf<SendPayment>()
    for (creditor in creditors) {
        var need = creditor.balance
        while (need > 0) {
            val index = donors.indexOfFirst { it.second == need }.takeIf { it >= 0 }
                ?: donors.indices.filter { donors[it].second < need }.maxByOrNull { donors[it].second }
                ?: donors.indices.minBy { donors[it].second }
            val (id, amount) = donors.removeAt(index)
            result += SendPayment(id, creditor.id, amount)
            need -= amount
        }
        if (need < 0) donors += creditor.id to -need
    }
    check(donors.isEmpty())
    return result
}

internal fun verifySendPlan(plan: SendPlan) {
    val units = plan.units.associateBy { it.id }
    check(plan.payments.map { it.from }.distinct().size == plan.payments.size) { "A unit would send twice." }
    val received = units.keys.associateWith { 0L }.toMutableMap()
    val available = units.mapValues { (_, u) -> maxOf(0L, -u.balance) }.toMutableMap()
    plan.payments.forEach { p ->
        check(p.from in units && p.to in units && p.from != p.to && p.amount > 0)
        check(available.getValue(p.from) >= p.amount) { "A forwarding payment precedes its funds." }
        available[p.from] = available.getValue(p.from) - p.amount
        available[p.to] = available.getValue(p.to) + p.amount
        received[p.from] = received.getValue(p.from) - p.amount
        received[p.to] = received.getValue(p.to) + p.amount
    }
    units.forEach { (id, unit) -> check(received.getValue(id) == unit.balance) { "Settlement does not balance." } }
    val edges = plan.payments.associate { it.from to it.to }
    units.keys.forEach { id ->
        val seen = mutableSetOf<String>(); var cursor: String? = id
        while (cursor != null) { check(seen.add(cursor)) { "Settlement contains a cycle." }; cursor = edges[cursor] }
    }
}

internal fun SendSplit.financialEdit(change: (SendSplit) -> SendSplit): SendSplit {
    check(!locked) { "Unmark paid sends before changing people or amounts." }
    return change(this).copy(plan = null, paid = emptySet())
}
internal fun SendSplit.markPaid(key: String): SendSplit {
    val p = requireNotNull(plan).payments.first { it.key == key }
    if (key in paid) {
        check(plan.payments.none { it.from == p.to && it.key in paid }) { "Unmark ${unitName(plan.unit(p.to))}'s send first." }
        return copy(paid = paid - key)
    }
    check(plan.waitingFor(p, paid).isEmpty()) { "Mark the incoming sends paid first." }
    return copy(paid = paid + key)
}

internal fun SendSplit.encodeSend(): JSONObject = JSONObject().apply {
    put("id", id); put("title", title); put("currency", currency); put("settle", settle); put("editing", editing); put("updated", updated)
    put("people", JSONArray(people.map { p -> JSONObject().put("id", p.id).put("name", p.name).put("group", p.group) }))
    put("expenses", JSONArray(expenses.map { e -> JSONObject().put("id", e.id).put("title", e.title).put("amount", e.amount)
        .put("payer", e.payer).put("everyone", e.everyone).put("members", JSONArray(e.members.toList())) }))
    put("paid", JSONArray(paid.toList()))
    plan?.let { plan -> put("plan", JSONObject().put("minimum", plan.minimum)
        .put("units", JSONArray(plan.units.map { u -> JSONObject().put("id", u.id).put("names", u.names).put("members", JSONArray(u.members))
            .put("paid", u.paid).put("share", u.share) }))
        .put("payments", JSONArray(plan.payments.map { p -> JSONObject().put("from", p.from).put("to", p.to).put("amount", p.amount) }))) }
}
private fun JSONArray.strings() = List(length()) { getString(it) }
private fun JSONObject.nullString(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
internal fun decodeSend(json: JSONObject): SendSplit {
    val people = json.getJSONArray("people").let { rows -> List(rows.length()) { rows.getJSONObject(it).let { p -> SendPerson(p.getString("id"), p.getString("name"), p.nullString("group")) } } }
    val expenses = json.getJSONArray("expenses").let { rows -> List(rows.length()) { rows.getJSONObject(it).let { e ->
        SendExpense(e.getString("id"), e.getString("title"), e.getString("amount"), e.nullString("payer"), e.getBoolean("everyone"), e.getJSONArray("members").strings().toSet()) } } }
    val plan = json.optJSONObject("plan")?.let { p ->
        val units = p.getJSONArray("units").let { rows -> List(rows.length()) { rows.getJSONObject(it).let { u ->
            SendUnit(u.getString("id"), u.getString("names"), u.getJSONArray("members").strings(), u.getLong("paid"), u.getLong("share")) } } }
        val payments = p.getJSONArray("payments").let { rows -> List(rows.length()) { rows.getJSONObject(it).let { r -> SendPayment(r.getString("from"), r.getString("to"), r.getLong("amount")) } } }
        SendPlan(units, payments, p.getBoolean("minimum")).also(::verifySendPlan)
    }
    val paid = json.optJSONArray("paid")?.strings()?.toSet().orEmpty()
    require(paid.all { key -> plan?.payments?.any { it.key == key } == true })
    // Earlier versions kept a tab index and a full-screen editor; map them onto the single list.
    val settle = if (json.has("settle")) json.getBoolean("settle") else json.optInt("tab") == 2
    val editing = if (json.has("editing")) json.nullString("editing")
        else json.nullString("editor")?.takeIf { it.startsWith("expense:") }?.substringAfter(':')
    return SendSplit(json.getString("id"), json.getString("title"), json.optString("currency", "kr"), people, expenses, plan, paid,
        settle, editing?.takeIf { id -> expenses.any { it.id == id } }, json.optLong("updated"))
}
