package dev.count.ledger.ui

import androidx.compose.runtime.staticCompositionLocalOf
import dev.count.ledger.data.StatisticsPeriod
import dev.count.ledger.data.periodTrendMonths
import dev.count.ledger.data.statisticsPeriodRange
import kotlinx.serialization.Serializable

@Serializable
data class AiStatsScope(
    val start: String,
    val end: String,
    val direction: String? = null,
    val categoryId: Long? = null,
    val categoryExact: Boolean = false,
)

internal const val AI_STATS_UNCLASSIFIED_CATEGORY_ID = 0L
internal const val AI_STATS_SOURCE_KEY = "statistics-ai"

internal val LocalAiStats = staticCompositionLocalOf<((AiStatsScope) -> Unit)?> { null }

internal fun StatisticsPeriod.toAiStatsScope(
    direction: String? = null,
    categoryId: Long? = null,
    categoryExact: Boolean = false,
    trend: Boolean = false,
): AiStatsScope {
    val (start, endExclusive) = statisticsPeriodRange(this)
    val startDate = if (trend) periodTrendMonths(this).first().atDay(1) else start
    return AiStatsScope(startDate.toString(), endExclusive.minusDays(1).toString(), direction, categoryId, categoryExact)
}
