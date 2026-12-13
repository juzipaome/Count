package dev.count.ledger.ui

import dev.count.ledger.core.Money
import java.math.BigDecimal
import java.math.RoundingMode

internal const val amountOperators = "+−×÷-*/"
internal const val maxExpressionLength = 128
private val operand = Regex("""(?:[0-9]+(?:\.[0-9]{0,2})?|\.[0-9]{1,2})""")

private fun String.isAmountExpression(): Boolean =
    indices.any { it > 0 && this[it] in amountOperators }

// An unfinished calculation cannot replace the amount in a persisted recognition draft.
internal fun draftAmountMinor(text: String, original: Long?): Long? =
    if (text.isAmountExpression()) original
    else runCatching { Money.parse(text) }.getOrNull()?.takeIf { it > 0 }

internal data class RecordingCalculation(val result: String?, val hint: String)

internal fun previewCalculation(text: String): RecordingCalculation? {
    if (!text.isAmountExpression()) return null
    if (text.length > maxExpressionLength) return RecordingCalculation(null, "算式过长")
    if (text.last() in amountOperators) return RecordingCalculation(null, "请输入下一个数")
    return try {
        val result = evaluateAmount(text)
        if (result <= 0) RecordingCalculation(null, "金额必须大于0")
        else Money.format(result).let { RecordingCalculation(it, "= $it") }
    } catch (error: IllegalArgumentException) {
        RecordingCalculation(null, error.message ?: "请检查算式")
    }
}

// Keep each product and the running sum as fractions. Round only once, even for 1÷3×3.
private fun evaluateAmount(text: String): Long {
    var sum = BigDecimal.ZERO
    var denominator = BigDecimal.ONE
    var product = BigDecimal.ONE
    var divisor = BigDecimal.ONE
    var index = 0
    var operation = '+'
    while (index < text.length) {
        val number = requireNotNull(operand.matchAt(text, index)) { "请检查算式" }.value
        val value = BigDecimal.valueOf(Money.parse(number), 2)
        when (operation) {
            '+' -> product = value
            '-', '−' -> product = -value
            '*', '×' -> product *= value
            '/', '÷' -> {
                require(value.signum() != 0) { "除数不能为零" }
                divisor *= value
            }
            else -> throw IllegalArgumentException("请检查算式")
        }
        index += number.length
        val next = text.getOrNull(index)
        if (next == null || next == '+' || next == '-' || next == '−') {
            sum = sum * divisor + product * denominator
            denominator *= divisor
            divisor = BigDecimal.ONE
        }
        operation = next ?: break
        index++
        require(index < text.length) { "请检查算式" }
    }
    return Money.parse(sum.divide(denominator, 2, RoundingMode.HALF_UP).toPlainString())
}
