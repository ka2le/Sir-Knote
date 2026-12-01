package dev.kalle.aichat

import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.pow

// Only arithmetic is accepted from a model or an edited preview.
internal class Arithmetic(private val source: String) {
    private var index = 0
    private val precision = MathContext.DECIMAL128

    fun evaluate(): String {
        require(source.length <= 240) { "Use an expression of 240 characters or fewer." }
        val value = sum()
        skipSpaces()
        require(index == source.length) { "Use numbers, parentheses and the operators + − × ÷." }
        return value.stripTrailingZeros().toPlainString()
    }

    private fun skipSpaces() { while (source.getOrNull(index)?.isWhitespace() == true) index++ }
    private fun take(char: Char): Boolean {
        skipSpaces()
        if (source.getOrNull(index) != char) return false
        index++
        return true
    }

    private fun sum(): BigDecimal {
        var value = product()
        while (true) value = when {
            take('+') -> value.add(product(), precision)
            take('-') || take('−') -> value.subtract(product(), precision)
            else -> return bounded(value)
        }
    }

    private fun product(): BigDecimal {
        var value = factor()
        while (true) value = when {
            take('*') || take('×') -> value.multiply(factor(), precision)
            take('/') || take('÷') -> {
                val divisor = factor()
                require(divisor.signum() != 0) { "Cannot divide by zero." }
                value.divide(divisor, precision)
            }
            else -> return value
        }
    }

    private fun factor(): BigDecimal {
        if (take('-') || take('−')) return factor().negate()
        if (take('+')) return factor()
        var value = atom()
        while (take('%')) value = value.divide(BigDecimal(100), precision)
        if (take('^')) {
            val exponent = factor()
            val integer = runCatching { exponent.intValueExact() }.getOrNull()
            require(exponent.abs() <= BigDecimal(1000)) { "Use a power between −1000 and 1000." }
            value = if (integer != null) {
                require(!(value.signum() == 0 && integer < 0)) { "Cannot divide by zero." }
                if (integer < 0) BigDecimal.ONE.divide(value.pow(-integer, precision), precision) else value.pow(integer, precision)
            } else {
                val result = value.toDouble().pow(exponent.toDouble())
                require(result.isFinite()) { "This power has no finite real result." }
                BigDecimal.valueOf(result)
            }
        }
        return bounded(value)
    }

    private fun bounded(value: BigDecimal): BigDecimal {
        require(value.precision() - value.scale() <= 1200 && value.scale() <= 1200) { "The result is too large or small." }
        return value
    }

    private fun atom(): BigDecimal {
        skipSpaces()
        if (source.regionMatches(index, "sqrt", 0, 4, ignoreCase = true)) {
            index += 4
            require(take('(')) { "Use sqrt(number)." }
            val value = sum()
            require(take(')')) { "Add the closing parenthesis." }
            require(value.signum() >= 0) { "A negative number has no real square root." }
            if (value.signum() == 0) return BigDecimal.ZERO
            var guess = BigDecimal.ONE.scaleByPowerOfTen((value.precision() - value.scale()) / 2)
            repeat(40) { guess = guess.add(value.divide(guess, precision), precision).divide(BigDecimal(2), precision) }
            return guess
        }
        if (source.regionMatches(index, "pi", 0, 2, ignoreCase = true)) { index += 2; return BigDecimal("3.141592653589793238462643383279503") }
        if (take('(')) {
            val value = sum()
            require(take(')')) { "Add the closing parenthesis." }
            return value
        }
        val start = index
        while (source.getOrNull(index)?.isDigit() == true || source.getOrNull(index) == '.') index++
        return source.substring(start, index).toBigDecimalOrNull()
            ?: throw IllegalArgumentException("Enter a decimal number at position ${start + 1}.")
    }
}

internal fun directCalculation(input: String): Finding? {
    val rows = input.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (rows.size > 1 && rows.all { it.matches(Regex("[+-]?[0-9]+(?:\\.[0-9]+)?")) }) {
        val sum = rows.joinToString(" + ")
        if (sum.length <= 240) return Finding(sum, "Add the ${rows.size} amounts, one per line.")
    }
    val expression = repairExpression(input)
    val remainder = expression.replace(Regex("sqrt|pi", RegexOption.IGNORE_CASE), "")
    return if (expression.isNotEmpty() && remainder.all { it.isDigit() || it in ".+-−*×/÷()^%" || it.isWhitespace() })
        Finding(expression, if (expression == input.trim()) "Use the expression as entered." else "Interpreted as $expression") else null
}

internal fun repairExpression(input: String): String {
    var expression = input.trim().lowercase(java.util.Locale.ROOT)
        .replace('×', '*').replace('÷', '/').replace('−', '-').replace("²", "^2").replace("³", "^3").replace("π", "pi")
        .replace(Regex("(?<=\\d),(?=\\d)"), ".")
    val words = listOf("kvadratroten ur" to "sqrt", "roten ur" to "sqrt", "square root of" to "sqrt",
        "square root" to "sqrt", "upphöjt till" to "^", "to the power of" to "^", "delat med" to "/",
        "divided by" to "/", "multiplied by" to "*", "gånger" to "*", "times" to "*", "plus" to "+", "minus" to "-",
        "procent av" to "/100 *", "percent of" to "/100 *", "procent" to "%")
    words.forEach { (word, symbol) -> expression = expression.replace(Regex("\\b${Regex.escape(word)}\\b"), symbol) }
    expression = expression.replace(Regex("(?:sqrt\\s+|√\\s*)([0-9]+(?:\\.[0-9]+)?)")) { "sqrt(${it.groupValues[1]})" }
        .replace("√", "sqrt")
        .replace(Regex("(?<=[0-9)])\\s*(?=\\(|sqrt|pi)"), "*")
    var balance = 0
    for (c in expression) { if (c == '(') balance++; if (c == ')') balance-- }
    if (balance in 1..32) expression += ")".repeat(balance)
    return expression
}

private val decimalLiteral = Regex("""[0-9]+(?:\.[0-9]+)?""")
internal fun unusedNumbers(source: String, expression: String): List<String> {
    fun numbers(text: String) = decimalLiteral.findAll(text).map { it.value.toBigDecimal().stripTrailingZeros() }
    val used = numbers(expression).toSet()
    return numbers(source).distinct().filter { it !in used }.map { it.toPlainString() }.toList()
}

// A small model can silently assume "between us" means two. Require an explicit
// count for a suggested equal split, independently of the model's explanation.
private val sharing = Regex("""\b(split|splitting|share|shared|sharing|divide|divided)\b""", RegexOption.IGNORE_CASE)
private const val countWord = """(?:\d+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|both)"""
private val statedSplit = Regex(
    """\b(?:between|among|amongst|across|into|by)\s+(?:the\s+)?$countWord\b""" +
        """|\b$countWord\s+(?:of us|people|persons?|friends?|adults?|kids?|diners?|guests?|travel+ers?|passengers?|shares?|ways?|parts?|installments?)\b""" +
        """|\b(?:half|halves|thirds|quarters|both of us)\b|\d\s*%""", RegexOption.IGNORE_CASE)

internal fun reviewCalculation(source: String, suggestion: Finding): Finding {
    val divides = '/' in suggestion.front || '÷' in suggestion.front
    if (divides && sharing.containsMatchIn(source) && !statedSplit.containsMatchIn(source))
        return Finding("", "How many equal shares should I use? Add the count, for example “between 3 people”.")
    return suggestion
}
