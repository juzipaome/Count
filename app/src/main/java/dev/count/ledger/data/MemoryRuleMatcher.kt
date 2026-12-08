package dev.count.ledger.data

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import java.util.Locale

data class MemoryRuleMatch(
    val rule: ClassificationRule,
    val categoryId: Long,
    val recommendedNote: String?,
)

object MemoryRuleMatcher {
    private val whitespaceRegex = Regex("""\s+""")

    fun normalizeMerchantKey(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            when (ch) {
                '\u3000' -> sb.append(' ')
                in '\uFF01'..'\uFF5E' -> sb.append((ch.code - 0xFEE0).toChar())
                else -> sb.append(ch)
            }
        }
        return whitespaceRegex.replace(sb.toString().trim(), " ")
            .lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() }
    }

    fun isEligibleAutoLearnMerchant(raw: String?): Boolean {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (AutomationDraftPayload.isGenericPlatformMerchant(trimmed)) return false
        val normalized = normalizeMerchantKey(trimmed) ?: return false
        return !AutomationDraftPayload.isGenericPlatformMerchant(normalized)
    }

    fun buildSelectableCategoryIds(
        categories: List<Category>,
        direction: String,
    ): Set<Long> {
        val active = categories.filter { it.direction == direction && !it.archived }
        val activeRoots = active.filter { it.parentId == null }.mapTo(HashSet()) { it.id }
        return active.filter { it.parentId == null || it.parentId in activeRoots }
            .mapTo(HashSet()) { it.id }
    }

    fun matchRule(
        direction: String,
        platform: AutomationPlatform?,
        merchant: String?,
        parsedNote: String?,
        itemNames: List<String>,
        rules: List<ClassificationRule>,
        selectableCategoryIds: Set<Long>,
    ): MemoryRuleMatch? {
        if (direction != "EXPENSE" && direction != "INCOME") return null
        if (rules.isEmpty() || selectableCategoryIds.isEmpty()) return null
        val normalizedMerchant = normalizeMerchantKey(merchant)
        val containsTargets = buildList {
            if (normalizedMerchant != null) add(normalizedMerchant)
            normalizeMerchantKey(parsedNote)?.let(::add)
            itemNames.mapNotNull(::normalizeMerchantKey).forEach(::add)
        }.distinct()
        if (normalizedMerchant == null && containsTargets.isEmpty()) return null

        val platformId = platform?.id
        val matched = rules.filter { rule ->
            if (rule.direction != direction) return@filter false
            if (rule.categoryId !in selectableCategoryIds) return@filter false
            if (rule.sourcePlatform != null && !rule.sourcePlatform.equals(platformId, ignoreCase = true)) {
                return@filter false
            }
            when (rule.matchType) {
                ClassificationRule.MATCH_EXACT ->
                    normalizedMerchant != null && normalizedMerchant == rule.normalizedPattern
                ClassificationRule.MATCH_CONTAINS ->
                    containsTargets.any { target -> target.contains(rule.normalizedPattern) }
                else -> false
            }
        }
        val best = matched.minWithOrNull(
            compareBy<ClassificationRule>(
                { if (it.matchType == ClassificationRule.MATCH_EXACT) 0 else 1 },
                { if (it.sourcePlatform != null) 0 else 1 },
                { if (it.origin == ClassificationRule.ORIGIN_MANUAL) 0 else 1 },
                { -it.normalizedPattern.length },
                { -it.updatedAt },
                { -it.id },
            ),
        ) ?: return null

        return MemoryRuleMatch(
            rule = best,
            categoryId = best.categoryId,
            recommendedNote = best.recommendedNote?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
