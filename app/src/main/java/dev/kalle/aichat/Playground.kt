package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal enum class WorkspaceTab(val label: String, val icon: Int) {
    CHAT("Chat", R.drawable.ic_bubble),
    PLAYGROUND("Playground", R.drawable.ic_flask),
    NOTES("Notes", R.drawable.ic_note),
}

internal data class Finding(val front: String, val back: String)

internal enum class Experiment(
    val title: String, val description: String, val icon: Int, val inputLabel: String, val runLabel: String,
    val frontKey: String, val backKey: String, val task: String, val example: String, val worked: List<Finding>,
) {
    CALCULATOR("Calculator", "Keypad, repaired expressions, powers and Swedish or English input.",
        R.drawable.ic_calculator, "What would you like to calculate?", "Suggest expression", "expression", "detail",
        "Translate the request into one arithmetic expression using only decimal numbers, parentheses and + - * /. " +
            "Do not calculate the result. Explain the units and any interpretation in detail. Preserve all supplied quantities. " +
            "When a necessary value is missing or the currencies differ without a rate, use an empty expression and ask one " +
            "focused question in detail. Never guess a party size. For a shared bill, put the entire combined cost in " +
            "parentheses before dividing by the number of people. Return exactly one object inside the array.",
        "Split two pizzas at 12.50 each and an 8 euro salad between three people.",
        listOf(Finding("(2 * 12.50 + 8) / 3", "Euros per person, split equally three ways."))),
    ACTIONS("Action List", "Find unfinished tasks in a rambling note and choose which ones to keep.",
        R.drawable.ic_list, "Rough notes", "Find tasks", "task", "source_id",
        "Pick up to six unfinished commitments, including promises by other people. Keep names and deadlines. " +
            "Omit past actions, cancellations and hypothetical ideas. Write one action and its numbered source ID per task. Return [] if none.",
        "Game night is Friday. I already booked the room. Mira will bring the dice. I still need to print " +
            "the maps before lunch. Forget the name tags. We might try a tournament someday.",
        listOf(Finding("Mira to bring the dice", "Mira will bring the dice."),
            Finding("Print the maps before lunch", "I still need to print the maps before lunch."))),
    RECALL("Recall Cards", "Turn a passage into questions you can answer from memory.",
        R.drawable.ic_note, "Study material", "Make cards", "question", "source_id",
        "Write up to four short questions. The cited source line itself must answer the question exactly as written. " +
            "Ask what, when or how unless the source explicitly gives a reason. Supply the source ID for the answer. " +
            "Keep answers out of the questions. Return [] if there are no facts.",
        "Our rover has two sensors. The bumper stops the wheels on contact. The range sensor slows the rover " +
            "before it reaches a wall. In docking mode the rover ignores the range sensor but still obeys the bumper.",
        listOf(Finding("Which sensor can slow the rover before contact?", "The range sensor."),
            Finding("What still stops the rover in docking mode?", "The bumper stops the wheels on contact."),
            Finding("How does docking mode change the rover’s response to a wall?",
                "It ignores the range sensor, so it can approach until the bumper makes contact."))),
    RULES("Rule Tester", "Try a rule against boundary cases and see where two readers could disagree.",
        R.drawable.ic_flask, "Rule or procedure", "Test rule", "situation", "ruling",
        "Invent up to three short, concrete test situations for the supplied rule, including a boundary case. " +
            "For each, explain what the wording decides. When it leaves a gap, identify the exact missing decision. " +
            "Do not invent extra rules. An unstated tie-breaker is a gap: explicitly say the rule does not specify the result; never invent a no-score or shared-score ruling. " +
            "Include a tied case if the rule compares the highest or lowest quantity. Give at least one case. If no rule is stated, use the situation to ask " +
            "for the missing rule and explain in the ruling what decision a test would need.",
        "At the end of a round, the player holding the most crystals gains one point. A player with " +
            "no crystals may draw a card instead.",
        listOf(Finding("Inez has four crystals and Sol has three at the end of the round.",
            "Inez gains one point. She is the only player holding the most crystals."),
            Finding("Inez and Sol each finish with four crystals.", "The rule gives no tie-breaker. Do both score, or neither?"),
            Finding("Both players finish with zero crystals.", "Both may draw a card. The rule leaves scoring a zero-crystal tie unresolved."))),
    ;

    fun prompt(source: String, template: String = defaultPromptTemplate()): String {
        val data = if (this == ACTIONS || this == RECALL) JSONObject().apply {
            sourceLines(source).forEachIndexed { i, line -> put((i + 1).toString(), line) }
        }.toString() else JSONObject.quote(source)
        return renderPrompt(template, mapOf("source" to data))
    }

    fun defaultPromptTemplate(): String {
        return when (this) {
            CALCULATOR -> """
            $task
            Request: Share four tickets at 7 each plus a 5 parking fee among two adults.
            Reply: [{"expression":"(4 * 7 + 5) / 2","detail":"Four tickets and parking, shared equally between two adults."}]
            Request: Split 17 for lunch between us.
            Reply: [{"expression":"","detail":"How many people are sharing lunch?"}]
            Request: {{source}}
            Reply:
        """.trimIndent()
            ACTIONS, RECALL -> {
                val demonstration = if (this == ACTIONS)
                    """Lines: {"1":"I already ordered the tiles.","2":"Jo will bring the glue on Sunday.","3":"Forget the paint."}
                       |Reply: [{"task":"Jo to bring the glue on Sunday","source_id":"2"}]""".trimMargin()
                else """Lines: {"1":"The relay opens when the tank is full.","2":"A red lamp signals low pressure."}
                       |Reply: [{"question":"When does the relay open?","source_id":"1"},{"question":"What does the red lamp signal?","source_id":"2"}]""".trimMargin()
                "$task\n$demonstration\nLines: {{source}}\nReply:"
            }
            RULES -> """
                $task
                Rule: A booking for more than five guests needs a deposit.
                Reply: [{"situation":"Five guests book.","ruling":"No deposit is required at exactly five."},{"situation":"Six guests book.","ruling":"Six is more than five, so a deposit is required."},{"situation":"A confirmed party of four later adds two guests.","ruling":"The rule does not say when group size is checked."}]
                Rule: {{source}}
                Reply:
            """.trimIndent()
        }
    }

    private fun sourceLines(source: String) = source.split(Regex("""\n+|(?<=[.!?。！？])\s+"""))
        .map(String::trim).filter { it.isNotEmpty() && (this != ACTIONS || !it.startsWith("[x]", ignoreCase = true)) }

    // Fixed field names keep small GGUF models inside the output format consumed by each control.
    fun grammar(): String {
        val rows = when (this) {
            CALCULATOR -> "row"
            ACTIONS -> "(row (ws \",\" ws row){0,5})?"
            RECALL -> "(row (ws \",\" ws row){0,3})?"
            RULES -> "row (ws \",\" ws row){0,2}"
        }
        return """
            root ::= "[" ws $rows ws "]"
            row ::= "{" ws "\"$frontKey\"" ws ":" ws string ws "," ws "\"$backKey\"" ws ":" ws string ws "}"
            string ::= "\"" ([^"\\\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}))* "\""
            ws ::= [ \t\n\r]{0,8}
        """.trimIndent()
    }

    fun parse(answer: String, source: String): List<Finding> {
        val invalid = "The model didn’t return the expected fields. Try again or shorten the input."
        val rows = when (val json = replyJson(answer)) {
            is JSONArray -> json
            is JSONObject -> JSONArray().put(json)
            else -> throw IllegalArgumentException(invalid)
        }
        if (this == CALCULATOR) require(rows.length() == 1) { invalid }
        val lines = if (this == ACTIONS || this == RECALL) sourceLines(source) else null
        return List(rows.length()) { index ->
            val row = requireNotNull(rows.optJSONObject(index)) { invalid }
            fun field(key: String) = (row.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() || (this == CALCULATOR && key == frontKey) }
                ?: throw IllegalArgumentException(invalid)
            val evidence = if (lines == null) field(backKey) else {
                val id = row.optString(backKey).toIntOrNull()
                requireNotNull(id?.let { lines.getOrNull(it - 1) }) { "The model cited a missing source line. Try again." }
            }
            val finding = Finding(field(frontKey), evidence)
            if (this == CALCULATOR) reviewCalculation(source, finding) else finding
        }.distinctBy { it.front.lowercase() }
    }
}

internal const val PLAYGROUND_INPUT_LIMIT = 3600
internal data class Trial(
    val input: String = "", val findings: List<Finding>? = null, val exampleResult: Boolean = false,
    val error: String? = null, val resultId: String = "", val savedChecklist: String? = null,
)

internal fun Note.playgroundText(): String {
    if (listKind == PodcastNotesWire.KIND) return (listOf(title, fieldWithFileNames("body")) + podcastEntries().sortedWith(PodcastNotesWire.order).map { "${it.position.label}\n${fieldWithFileNames("item:${it.id}")}" }).filter { it.isNotBlank() }.joinToString("\n\n")
    if(listKind==BookNotesWire.KIND) return (listOf(title,fieldWithFileNames("body")) + items.map { row ->
        row.passage?.let { "Page ${it.pageNumber?.toString() ?: "…"} · ${"%.1f%%".format(java.util.Locale.US,it.percent)}\n“${it.quote}”\n${fieldWithFileNames("item:${row.id}")}" } ?: fieldWithFileNames("item:${row.id}")
    }).filter { it.isNotBlank() }.joinToString("\n\n")
    return listOf(title, if (checklist) items.filter { it.text.isNotBlank() || files.any { f -> f.field == "item:${it.id}" } }
    .joinToString("\n") { if (it.section) "── ${it.text} ──" else (if (it.checked) "[x] " else "[ ] ") +
        (if (effectiveKind() == TimestampedList.KIND) "${TimestampedList.display(it)} · " else "") + fieldWithFileNames("item:${it.id}") } else fieldWithFileNames("body"))
    .filter { it.isNotBlank() }.joinToString("\n\n")
}
