package dev.count.ledger.core

import java.math.BigDecimal

object Money {
    fun parse(text: String): Long {
        val value = text.trim()
        require(value.matches(Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"))) { "请填写有效金额" }
        return try {
            BigDecimal(value).movePointRight(2).longValueExact()
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("金额超出整数范围，或小数位超过两位", error)
        }
    }

    fun format(value: Long): String = BigDecimal.valueOf(value, 2).toPlainString()

    /**
     * Read-only display formatting with thousands separators and typographic minus (`−`).
     * Keep [format] for editable inputs, parsing, and spreadsheet numeric literals.
     */
    fun formatDisplay(value: Long): String {
        val plain = format(value)
        val negative = plain.startsWith('-')
        val unsigned = if (negative) plain.substring(1) else plain
        val dot = unsigned.indexOf('.')
        val intPart = if (dot >= 0) unsigned.substring(0, dot) else unsigned
        val fracPart = if (dot >= 0) unsigned.substring(dot) else ""
        val grouped = if (intPart.length <= 3) {
            intPart
        } else {
            buildString(intPart.length + (intPart.length - 1) / 3) {
                val firstGroup = intPart.length % 3
                var index = 0
                if (firstGroup > 0) {
                    append(intPart, 0, firstGroup)
                    index = firstGroup
                }
                while (index < intPart.length) {
                    if (index > 0) append(',')
                    append(intPart, index, index + 3)
                    index += 3
                }
            }
        }
        return if (negative) "−$grouped$fracPart" else "$grouped$fracPart"
    }

    fun add(left: Long, right: Long): Long = Math.addExact(left, right)
    fun subtract(left: Long, right: Long): Long = Math.subtractExact(left, right)
    fun negate(value: Long): Long = Math.negateExact(value)
}
