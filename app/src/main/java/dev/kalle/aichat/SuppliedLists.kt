package dev.kalle.aichat

// Imported explicitly from Notes; stable IDs prevent duplicate imports.
internal fun suppliedLists() = listOf(
    Note(id = "supplied-shopping-2026", checklist = true, title = "The shopping list", listKind = "shopping", cardView = true,
        revision = 1, items = listOf("Äpplen", "Mjölk", "Grädde", "Edamame", "Porridge", "--- övrigt ---").map { CheckItem(text = it) }),
    Note(id = "supplied-storage-2026", checklist = true, title = "Flyttlådor Magasinsgatan 9 D", listKind = "storage", cardView = true,
        revision = 1, body = "Förråd. Box numbers are kept as supplied, including the two entries numbered 7.",
        items = storageSample.trimIndent().lines().filter { it.isNotBlank() }.map { CheckItem(text = it) }),
)

private val storageSample = """
2 - Skolåda - vinterskor, barnskor, amandas vinterskor, broddar vinter till springskor,
4 - kläder som theo inte ska ha, stl 74 och 80, massa kläder, overaller mm
7 - bebiskläder, badrumsmatta rosa, pyjamasar stl 80 och 86, bebisbadhanduk, tunn overall 80, kläder 74-86, jackor 80 och 86,fodrat blått regnsett stl 86, fodrade stövlar ca 21/22, springskor 22, bebisvantar fodrade egn, blommig klänning stö 86, byxor stl 86, blå overall stön92(men liten)
9 - barnkläder, stl 104 och 86 blandat, klänningar, pyjamas, mm, pyjamasar stl 86, strumpor bebis, uv-dräckt blommig 86/92, köksleksake,vatten-ritpapper, mus-lådor
11 - Amandas kläder
19 - lägenhetslåda, manualer, kylskåpshyllor, bopärmar,
20 - kökslåda, bebistaörikar, extra kaffelådor, kryddburkar, nappar, twistshale-matt, ryggstöd bebisstol, beer pong muggar och bollar, pingisracket, sängben 10cm trä, sängben 20cm trä
21 - nostalgilåda, pokemonkort, hjalmar, zakis bröllopskläder, studentmössa, bygel och band till selmas matstol, amandas tavla, gamla geattiskort, björn med foto, leksaksbil gammal, amandas gamla barnböcker, amandas silverbestick, väldigt gamla viktiga papper, sittdel vagn, amandas låda med fotot, amandas koppar, molekylär-gastronomi-låda, amandas fat, skidjackor,
22 - bebisgrejer, teädgårdsgrejer, liten bärsele, vattenslang, åkpåse, kläder 56, mm, barnkläder blandat(ska sorteras) stl 86 klänningar,
24 - blandat, bebisgrejer, handledsskydd gravid, bärsele, gamla tunna vita gardiner, sprejfärg guld, bebiskläder stl 62 och stl 74, bebissteumpor, muslinfiltar, rocket vagn-skaker, jeansjacka stl 80?
25 - Påsk, fjädrar, påskägg, kanin-burk i keramik, elefant-prydnad (ska flyttas på - köksgrejer, soda stream, svarta kaffeburkar)
27 - bebisfiltar, madrasskydd, spjälsängs-lakan, bebiskudd-örngott, bebiskudde, bebiskläder stl 74/80/86, sommar/klänningar, uv dräkt stö 74,
28 - barnkläder, barn täcke, filt, kläder stl 80, träjor med volanger stl 90 och 100, kläder stl 80, blå jacka stl 80, skor stl 22
32 - bebiskläder, stl, 68 och 74, gravid-band med kardborre, stl 80 tröjor, byxor pyjamas
34 - SÄSONGSLÅDA, för små/övergivna vinterkläder,bebisnössor, amanda gamla jacka, små vinterjackor stl92,
35 - bebisleksaker, bebisböcker, ring-torn, fingedockor, stapel-klossar mjuka, träbil, skallra, leksaksmobil, brio hammar-bräda, rull-telefon,, brioa eull-giraff, med mera
37 - lila skidbyxor Amanda, babblarna-hjälm, gamla bibel-barnböcker, bröstpump-flaskor, teckningar, gamla.böcker att slänga?, barnböcker vi inte läser, bebisleksaker
46 - bröstpump, gamla tjejkläder, 56, 62, galjar trä
41 - Skolåda, massa skor, sommarskor, stövlar, barnskor, crocs mm mm
48 - spray-färg lådor, färgprover, selmas blåa väggfärg, MER PLATS
57 - sängben 4st 10cm 4st 20cm, jullampa stjärna MER PLATS
58 - jullåda
63 - SÄSONGSLÅDA, halsdukar, jeansjacka stl 104, vårjacka blommig stl 104, vantar, mössor, kepsar, knäskydd
65 - bebiskläder blandat, behöver sorteras, stl 44 till stl 56 blandat, kläder bebis balndat, 68, små vinterkläder <=68, gardiner vita tunna
66 - jullåda
67 - robotdammsugare snigel, tavla, MER PLATS
74 - 3d skrivar lådan, gamla prints, i7 dator liten stationär, filament, tools
77 - målarlåda, målarfärg, rollers, målar-tejp, målarbrickor, väggfärg vardagsrum, selmas väggfärg, snickerifärg grön
79 (gammal låda) - böcker, utskrivna foton, kalles naturbilder, harry potter, amandas plugg-böcker, amandas gamla saker, bebisfilt, docka, klocka
6 - Säsongslåda, amandas kläder, svart vinterjacka "får" amanda, knäskydd skate skydd selma, solhattar, blå fodrad regnjacka stl 74/80, vårskor stl 25 rosa, vårskor x3 stl 23,
7 - liten fläkt, beer pong, strand paddel, luftmadrass 80cm, , kratt-topp,, fågelmatare, twistshake matta och tallrikar, förlodlingslådor, påskägg
29 - kläder bebis balndat, 68, små vinterkläder <=68, gardiner vita tunna
33 - jullåda, julkrans, jullampa mm
36 - jullåda, julkulor, selmas jul
42 - rosa badmatta, bebishandduk, haklappar, klämmis hållare, snabba skor stl 20, blandat bebis kläder/barnkkäder stl 76ish MER PLATS
38 - NÄSTAN TOM, behöver sorteras, simmärken, rias matlåda, annas tmnt tröja, stor glödlampa
47 - vinterkläder, halsdukar, overaller, vantar, vinterjackor, selmas lila jacaka, flufdig vit barnjacka, siriushalsfuk, kalles röda halsdul, amandas stora halsduk, mössor cxb
"""
