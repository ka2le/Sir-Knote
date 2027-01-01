package dev.kalle.aichat

// Available without importing sample notes. Opening it for editing makes it an ordinary
// store-order list with this same identity, so existing selections follow every edit.
private val icaMaxi = Note(
    id = "sir-knote-ica-maxi", checklist = true, title = "ICA Maxi", listKind = "store_order",
    updated = 0, items = listOf(
        "Hem, kök & fritid", "Blommor", "Frukt & grönt", "Bröd & bageri",
        "Fisk & skaldjur", "Kött & fågel", "Chark & delikatesser", "Ost",
        "Mejeri & ägg", "Vegetariskt & kyld färdigmat", "Pasta, ris & konserver",
        "Kryddor, såser & olja", "Mjöl, socker & bakning", "Frukost, kaffe & te",
        "Barnmat & blöjor", "Hygien & hälsa", "Tvätt, städ & papper", "Djurmat",
        "Dryck", "Fryst & glass", "Kakor, godis & snacks",
    ).mapIndexed { index, text -> CheckItem(id = "ica-maxi-$index", text = text) },
)

internal class StoreOrders(notes: List<Note>, defaultId: String? = null) {
    val routes = buildList {
        notes.filterTo(this) { it.effectiveKind() == "store_order" }
        if (notes.none { it.id == icaMaxi.id }) add(icaMaxi)
    }

    // Adding the starter must not displace a previously automatic sole store, even
    // after opening the starter. Several personal routes still require a choice.
    val default = if (defaultId != null) routes.find { it.id == defaultId }
        else routes.singleOrNull { it.id != icaMaxi.id } ?: routes.singleOrNull()

    fun label(route: Note): String {
        val name = route.displayHeading
        val duplicate = route.id == icaMaxi.id && routes.any {
            it.id != route.id && it.displayHeading.trim().equals(name.trim(), ignoreCase = true)
        }
        return if (duplicate) ui("@1 · Built-in", name) else name
    }

    fun selected(note: Note, onceId: String? = null): Note? {
        val id = onceId ?: note.storeOrderId ?: default?.id
        return routes.find { it.id == id && it.id != note.id }
    }

    fun forSort(note: Note, onceId: String? = null): Note {
        val route = selected(note, onceId)
            ?: throw ActionProblem("No store order selected for ${note.heading}.", NoteRepair.STORE_ORDER)
        if (route.items.none { it.text.isNotBlank() })
            throw ActionProblem("${route.heading} is empty. Add the route sections in order.", NoteRepair.ROUTE, route.id)
        return route
    }
}
