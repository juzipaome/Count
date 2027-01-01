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
    private val genericProduct = Regex("""^(?:规格|型号|默认|商品|套餐|选项|共|等)(?:[\s:：]*[\da-z一二三四五六七八九十件项款套个]*)$""")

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

    internal fun merchantKey(raw: String?): String? =
        raw?.takeIf(::isEligibleAutoLearnMerchant)?.let(::normalizeMerchantKey)

    internal fun productKeys(names: List<String>): Set<String> =
        names.take(12).mapNotNull(::normalizeMerchantKey)
            .filterTo(mutableSetOf()) { it.length >= 2 && it.any(Char::isLetter) && !genericProduct.matches(it) }

    // The latest matching bills determine the preference without letting one exception replace it.
    internal fun consistentHistoryChoice(choices: Sequence<Pair<Long, Int>>): Long? {
        val recent = choices.take(8).toList()
        val weights = recent.groupingBy { it.first }.fold(0) { sum, choice -> sum + choice.second }
        val best = weights.maxByOrNull { it.value } ?: return null
        return best.key.takeIf { winner ->
            recent.count { it.first == winner } >= 3 && best.value * 4 >= recent.sumOf { it.second } * 3
        }
    }

    fun buildSelectableCategoryIds(
        categories: List<Category>,
        direction: String,
    ): Set<Long> {
        val active = categories.filter { it.direction == direction && !it.archived }
        val activeRoots = active.filter { it.parentId == null }.mapTo(HashSet()) { it.id }
        val activeChildren = active.filter { it.parentId != null && it.parentId in activeRoots }
        val parentsWithActiveChildren = activeChildren.mapNotNullTo(HashSet()) { it.parentId }
        return buildSet {
            activeChildren.forEach { add(it.id) }
            active.forEach { if (it.parentId == null && it.id !in parentsWithActiveChildren) add(it.id) }
        }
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
                { if (it.origin == ClassificationRule.ORIGIN_MANUAL) 0 else 1 },
                { if (it.matchType == ClassificationRule.MATCH_EXACT) 0 else 1 },
                { if (it.sourcePlatform != null) 0 else 1 },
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
