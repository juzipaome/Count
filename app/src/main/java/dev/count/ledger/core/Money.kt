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

    fun add(left: Long, right: Long): Long = Math.addExact(left, right)
    fun subtract(left: Long, right: Long): Long = Math.subtractExact(left, right)
    fun negate(value: Long): Long = Math.negateExact(value)
}
