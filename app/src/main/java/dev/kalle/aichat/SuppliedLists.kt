package dev.kalle.aichat

// Imported explicitly from Notes; stable IDs prevent duplicate imports.
internal fun suppliedLists() = listOf(
    Note(id = "supplied-shopping-2026", checklist = true, title = "The shopping list", listKind = "shopping", cardView = true,
        revision = 1, items = listOf("Äpplen", "Mjölk", "Grädde", "Edamame", "Porridge", "--- övrigt ---").map { CheckItem(text = it) }),
    Note(id = "supplied-storage-2026", checklist = true, title = "Example storage boxes", listKind = "storage", cardView = true,
        revision = 1, body = "Förråd. Box numbers are kept as supplied, including the two entries numbered 7.",
        items = storageSample.trimIndent().lines().filter { it.isNotBlank() }.map { CheckItem(text = it) }).prepareMovingBoxes(),
)

// Fictional examples; repeated box numbers are intentional.
private val storageSample = """
2 - Winter scarves, gloves, hats, boots
4 - Books, notebooks
7 - Kitchen utensils, cups
7 - Tools, spare cables
8 - Tent, sleeping bags
9 - Paint, brushes
10 - Winter scarves, gloves, hats, boots
11 - Books, notebooks
12 - Kitchen utensils, cups
13 - Tools, spare cables
14 - Tent, sleeping bags
15 - Paint, brushes
16 - Winter scarves, gloves, hats, boots
17 - Books, notebooks
18 - Kitchen utensils, cups
19 - Tools, spare cables
20 - Tent, sleeping bags
21 - Tablecloth, napkins, candles
22 - Winter scarves, gloves, hats, boots
23 - Books, notebooks
24 - Kitchen utensils, cups
25 - Bowls, cups, forks, plates, cutlery (red, blue)
26 - Tent, sleeping bags
27 - Paint, brushes
28 - Winter scarves, gloves, hats, boots
29 - Books, notebooks
30 - Kitchen utensils, cups
31 - Tools, spare cables
32 - tröjor, stl, 98 och 104, skor, stl 80 tröjor
33 - Paint, brushes
34 - hats, kläder, 92, 98
35 - Chairs, lamp, desk, med mera
36 - Kitchen utensils, cups
37 - Tools, spare cables
58 - Christmas tree, lights
66 - Christmas stars, ribbons
79 (gammal låda) - böcker, tidningar
"""
