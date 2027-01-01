package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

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
