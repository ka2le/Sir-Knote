package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StoreOrdersTest {
    private val shopping = Note(id = "shop", checklist = true, listKind = "shopping",
        items = listOf(CheckItem(text = "Mjölk"), CheckItem(text = "Äpplen")))
    private val willys = Note(id = "a", checklist = true, listKind = "store_order", title = "Willys",
        items = listOf(CheckItem(text = "Mejeri"), CheckItem(text = "Frukt")))
    private val other = willys.copy(id = "b", title = "Another store")
    private val ica = StoreOrders(emptyList()).routes.single()

    @Test fun starterIsAvailableWithoutSeedingNotesAndDoesNotDisplaceSolePersonalRoute() {
        assertEquals("ICA Maxi", ica.title)
        assertEquals(ica, StoreOrders(listOf(shopping)).forSort(shopping))
        assertEquals(ica.items.size, ica.items.distinctBy { it.id }.size)
        val saved = listOf(shopping, willys, Note(checklist = false, listKind = "store_order"))
        val orders = StoreOrders(saved)
        assertEquals(listOf(willys, ica), orders.routes)
        assertEquals(willys, orders.forSort(shopping))
        assertNull(StoreOrders(saved + other).selected(shopping))
    }

    @Test fun oneSortOverridesBothSelectionsWithoutChangingEitherEvenAfterReload() {
        val orders = StoreOrders(listOf(willys, other), defaultId = other.id)
        val pinned = shopping.copy(storeOrderId = willys.id)
        assertEquals(other, orders.forSort(shopping))
        assertEquals(willys, orders.forSort(pinned))
        assertEquals(ica, orders.forSort(pinned, onceId = ica.id))
        val sort = ShoppingSort(pinned, ica)
        val request = JSONObject(sort.prompt(PromptTemplate.SORT_REQUEST.system))
        assertEquals(ica.id, request.getJSONObject("store_note").getString("id"))
        val matches = sort.parse("""{"item_1":"Mejeri & ägg","item_2":"Frukt & grönt"}""")
        val sorted = pinned.applyFields(matches.fields)
        assertEquals(pinned.copy(items = pinned.items.reversed()), sorted)
        assertEquals(willys, orders.forSort(decodeNote(sorted.id, sorted.encode())))
        assertEquals(other, orders.forSort(shopping))
        assertEquals(other, orders.forSort(pinned.copy(storeOrderId = null)))
    }

    @Test fun savedStarterAndSameNamePersonalRouteKeepTheirOwnIdentities() {
        val custom = willys.copy(title = ica.title)
        val original = StoreOrders(listOf(custom))
        assertNotEquals(original.label(custom), original.label(ica))
        assertEquals(custom, original.forSort(shopping))
        val opened = decodeNote(ica.id, ica.encode())
        assertNotEquals(custom.title, StoreOrders(listOf(custom, opened)).label(opened))
        val edited = ica.copy(title = "My Maxi", items = ica.items.reversed(), body = "Frozen first")
        val orders = StoreOrders(listOf(custom, decodeNote(ica.id, edited.encode())), ica.id)
        assertEquals(2, orders.routes.size)
        assertEquals(edited, orders.forSort(shopping))
        assertEquals(custom, orders.forSort(shopping, custom.id))
        assertEquals(custom, StoreOrders(orders.routes).forSort(shopping))
    }

    @Test fun staleIdsNeverSilentlySortAtAnotherStoreAndEmptyOneTimeOrdersRepairTheRightList() {
        val empty = other.copy(items = listOf(CheckItem(text = " ")))
        val orders = StoreOrders(listOf(willys, empty), willys.id)
        val invalid = StoreOrders(listOf(willys, other.copy(listKind = "plain")), other.id)
        assertNull(invalid.selected(shopping))
        assertEquals(ica, invalid.forSort(shopping, ica.id))
        assertNull(orders.selected(shopping.copy(storeOrderId = "gone")))
        assertNull(orders.selected(shopping, "gone"))
        val failure = assertThrows(ActionProblem::class.java) { orders.forSort(shopping, empty.id) }
        assertEquals(NoteRepair.ROUTE, failure.repair)
        assertEquals(empty.id, failure.routeId)
        assertEquals(willys, orders.forSort(shopping))
    }

    @Test fun bothModelFormatsUseTheChosenRouteAndCacheDifferentWalkingOrdersSeparately() {
        val orders = StoreOrders(listOf(willys), defaultId = willys.id)
        for (compact in listOf(false, true)) {
            fun key(onceId: String?): String {
                val sort = ShoppingSort(shopping, orders.forSort(shopping, onceId), compact)
                return sortCacheKey("model", if (compact) sort.orderSystem() else "",
                    sort.prompt(PromptTemplate.SORT_REQUEST.system), shopping.items.map { it.section })
            }
            assertNotEquals(key(null), key(ica.id))
            assertEquals(key(null), key(willys.id))
        }
    }
}
