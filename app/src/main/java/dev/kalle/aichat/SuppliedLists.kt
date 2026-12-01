package dev.kalle.aichat

// Imported explicitly from Notes; stable IDs prevent duplicate imports.
internal fun suppliedLists() = listOf(
    Note(id = "supplied-shopping-2026", checklist = true, title = "The shopping list", listKind = "shopping", cardView = true,
        revision = 1, items = listOf("Äpplen", "Mjölk", "Grädde", "Edamame", "Porridge", "--- övrigt ---").map { CheckItem(text = it) }),
    Note(id = "supplied-storage-2026", checklist = true, title = "Example storage boxes", listKind = "storage", cardView = true,
        revision = 1, body = "Förråd. Box numbers are kept as supplied, including the two entries numbered 7.",
        items = storageSample.trimIndent().lines().filter { it.isNotBlank() }.map { CheckItem(text = it) }),
)

// Fictional examples; repeated box numbers are intentional.
private val storageSample = """
2 - Winter scarves and gloves
4 - Books and notebooks
7 - Kitchen utensils
7 - Spare cables and adapters
8 - Camping equipment
9 - Craft supplies
10 - Winter scarves and gloves
11 - Books and notebooks
12 - Kitchen utensils
13 - Spare cables and adapters
14 - Camping equipment
15 - Craft supplies
16 - Winter scarves and gloves
17 - Books and notebooks
18 - Kitchen utensils
19 - Spare cables and adapters
20 - Camping equipment
21 - Craft supplies
22 - Winter scarves and gloves
23 - Books and notebooks
24 - Kitchen utensils
25 - Spare cables and adapters
26 - Camping equipment
27 - Craft supplies
28 - Winter scarves and gloves
29 - Books and notebooks
30 - Kitchen utensils
31 - Spare cables and adapters
32 - Camping equipment
33 - Craft supplies
34 - Winter scarves and gloves
35 - Books and notebooks
36 - Kitchen utensils
37 - Spare cables and adapters
38 - Camping equipment
39 - Craft supplies
40 - Winter scarves and gloves
"""
