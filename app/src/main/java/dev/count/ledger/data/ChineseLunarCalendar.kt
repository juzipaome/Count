package dev.count.ledger.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Pure Kotlin Chinese lunisolar calendar, 24 solar terms, and common festival resolver
 * covering 1900-01-31 through 2100-12-31 without Android framework dependencies.
 */
internal data class ChineseLunarDate(
    val lunarYear: Int,
    val lunarMonth: Int,
    val lunarDay: Int,
    val isLeapMonth: Boolean,
    val monthDays: Int,
    val solarTerm: String? = null,
    val festival: String? = null,
) {
    /** Compact day label such as "初一", "十五", "廿六", "三十". */
    fun dayLabel(): String = ChineseLunarCalendar.formatLunarDay(lunarDay)

    /** Month name such as "正月", "冬月", "腊月", or "闰四月". */
    fun monthLabel(): String =
        (if (isLeapMonth) "闰" else "") + ChineseLunarCalendar.formatLunarMonth(lunarMonth)

    /**
     * Cell subtitle displayed on calendar grid when no transaction summary occupies the cell.
     * Priority: festival -> 24 solar term -> lunar month start -> lunar day.
     */
    fun gridSubtitle(): Pair<String, Boolean> = when {
        festival != null -> festival to true
        solarTerm != null -> solarTerm to true
        lunarDay == 1 -> monthLabel() to false
        else -> dayLabel() to false
    }
}

internal object ChineseLunarCalendar {
    private val MIN_SUPPORTED_DATE: LocalDate = LocalDate.of(1900, 1, 31)
    private val MAX_SUPPORTED_DATE: LocalDate = LocalDate.of(2100, 12, 31)
    private val BEIJING_OFFSET: ZoneOffset = ZoneOffset.ofHours(8)
    private val SOLAR_TERM_BASE_EPOCH_MS: Long =
        LocalDateTime.of(1900, 1, 6, 2, 5, 0).toInstant(BEIJING_OFFSET).toEpochMilli()
    private const val TROPICAL_YEAR_MS: Double = 31_556_925_974.7

    /**
     * Bit-packed lunisolar year lengths for lunar years 1900..2100 (verified against .NET ChineseLunisolarCalendar).
     * - bits 0..3: leap month (1..12, or 0 if none)
     * - bits 4..15: regular months 12..1 (bit (16 - m) == 1 means 30 days, 0 means 29 days)
     * - bit 16: leap month days (1 means 30 days, 0 means 29 days)
     */
    private val LUNAR_INFO: IntArray = intArrayOf(
        0x04bd8,
        0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, 0x04ae0,
        0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, 0x04970,
        0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, 0x06566,
        0x0d4a0, 0x0ea50, 0x16a95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, 0x0d4a0,
        0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, 0x06ca0,
        0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, 0x0aea6,
        0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, 0x096d0,
        0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, 0x095b0,
        0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, 0x04af5,
        0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0, 0x0c960,
        0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, 0x0a950,
        0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, 0x07954,
        0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, 0x05aa0,
        0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, 0x0b5a0,
        0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, 0x14b63,
        0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0, 0x092e0,
        0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, 0x052d0,
        0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, 0x0b273,
        0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d260, 0x0e968,
        0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a4d0, 0x0d150, 0x0f252, 0x0d520,
    )

    private val SOLAR_TERM_INFO: IntArray = intArrayOf(
        0, 21208, 42467, 63836, 85337, 107014,
        128867, 150921, 173149, 195551, 218072, 240693,
        263343, 285989, 308563, 331033, 353350, 375494,
        397447, 419210, 440795, 462224, 483532, 504758,
    )

    private val SOLAR_TERM_NAMES = arrayOf(
        "小寒", "大寒", "立春", "雨水", "惊蛰", "春分",
        "清明", "谷雨", "立夏", "小满", "芒种", "夏至",
        "小暑", "大暑", "立秋", "处暑", "白露", "秋分",
        "寒露", "霜降", "立冬", "小雪", "大雪", "冬至",
    )

    private val LUNAR_MONTH_NAMES = arrayOf(
        "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "冬月", "腊月",
    )

    private val CHINESE_NUMBERS = arrayOf("日", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十")
    private val CHINESE_PREFIX = arrayOf("初", "十", "廿", "三")

    private val LUNAR_FESTIVALS: Map<Pair<Int, Int>, String> = mapOf(
        (1 to 1) to "春节",
        (1 to 15) to "元宵节",
        (2 to 2) to "龙抬头",
        (5 to 5) to "端午节",
        (7 to 7) to "七夕节",
        (7 to 15) to "中元节",
        (8 to 15) to "中秋节",
        (9 to 9) to "重阳节",
        (12 to 8) to "腊八节",
        (12 to 23) to "小年",
    )

    private val SOLAR_FESTIVALS: Map<Pair<Int, Int>, String> = mapOf(
        (1 to 1) to "元旦",
        (2 to 14) to "情人节",
        (3 to 8) to "妇女节",
        (3 to 12) to "植树节",
        (5 to 1) to "劳动节",
        (5 to 4) to "青年节",
        (6 to 1) to "儿童节",
        (7 to 1) to "建党节",
        (8 to 1) to "建军节",
        (9 to 10) to "教师节",
        (10 to 1) to "国庆节",
        (12 to 24) to "平安夜",
        (12 to 25) to "圣诞节",
    )

    fun resolve(date: LocalDate): ChineseLunarDate? {
        if (date.isBefore(MIN_SUPPORTED_DATE) || date.isAfter(MAX_SUPPORTED_DATE)) return null
        var offset = ChronoUnit.DAYS.between(MIN_SUPPORTED_DATE, date).toInt()
        var lunarYear = 1900
        while (lunarYear <= 2100) {
            val daysInYear = lunarYearDays(lunarYear)
            if (offset < daysInYear) break
            offset -= daysInYear
            lunarYear++
        }
        val leapMonth = leapMonthOf(lunarYear)
        var isLeap = false
        var lunarMonth = 1
        var monthDays = 29
        while (lunarMonth <= 12) {
            monthDays = if (isLeap) leapMonthDays(lunarYear) else regularMonthDays(lunarYear, lunarMonth)
            if (offset < monthDays) break
            offset -= monthDays
            if (leapMonth > 0 && lunarMonth == leapMonth && !isLeap) {
                isLeap = true
            } else {
                if (isLeap) isLeap = false
                lunarMonth++
            }
        }
        val lunarDay = offset + 1
        val solarTerm = solarTermOf(date)
        val festival = resolveFestival(date, lunarYear, lunarMonth, lunarDay, isLeap, monthDays)
        return ChineseLunarDate(
            lunarYear = lunarYear,
            lunarMonth = lunarMonth,
            lunarDay = lunarDay,
            isLeapMonth = isLeap,
            monthDays = monthDays,
            solarTerm = solarTerm,
            festival = festival,
        )
    }

    fun formatLunarMonth(month: Int): String = LUNAR_MONTH_NAMES[(month - 1).coerceIn(0, 11)]

    fun formatLunarDay(day: Int): String = when (day) {
        10 -> "初十"
        20 -> "二十"
        30 -> "三十"
        else -> CHINESE_PREFIX[(day / 10).coerceIn(0, 3)] + CHINESE_NUMBERS[(day % 10).coerceIn(0, 9)]
    }

    private fun resolveFestival(
        date: LocalDate,
        lunarYear: Int,
        lunarMonth: Int,
        lunarDay: Int,
        isLeap: Boolean,
        monthDays: Int,
    ): String? {
        if (!isLeap) {
            if (lunarMonth == 12 && lunarDay == monthDays) return "除夕"
            LUNAR_FESTIVALS[lunarMonth to lunarDay]?.let { return it }
        }
        return SOLAR_FESTIVALS[date.monthValue to date.dayOfMonth]
    }

    private fun solarTermOf(date: LocalDate): String? {
        val termStartIndex = (date.monthValue - 1) * 2
        for (idx in termStartIndex..(termStartIndex + 1)) {
            val ms = SOLAR_TERM_BASE_EPOCH_MS +
                (TROPICAL_YEAR_MS * (date.year - 1900) + SOLAR_TERM_INFO[idx] * 60_000.0).toLong()
            val termDate = Instant.ofEpochMilli(ms).atOffset(BEIJING_OFFSET).toLocalDate()
            if (termDate == date) return SOLAR_TERM_NAMES[idx]
        }
        return null
    }

    private fun lunarYearDays(year: Int): Int {
        var total = 348
        val info = LUNAR_INFO[year - 1900]
        var mask = 0x8000
        while (mask > 0x8) {
            if ((info and mask) != 0) total += 1
            mask = mask shr 1
        }
        return total + leapMonthDays(year)
    }

    private fun leapMonthOf(year: Int): Int = LUNAR_INFO[year - 1900] and 0xf

    private fun leapMonthDays(year: Int): Int =
        if (leapMonthOf(year) == 0) 0
        else if ((LUNAR_INFO[year - 1900] and 0x10000) != 0) 30 else 29

    private fun regularMonthDays(year: Int, month: Int): Int =
        if ((LUNAR_INFO[year - 1900] and (0x10000 shr month)) != 0) 30 else 29
}
