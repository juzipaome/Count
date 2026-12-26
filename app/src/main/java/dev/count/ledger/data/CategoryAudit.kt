package dev.count.ledger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

internal data class CategoryAuditImpact(
    val category: Category,
    val path: String,
    val bills: List<BusinessTransaction>,
    val budgets: Set<Long>,
    val rules: Int,
    val preferences: Int,
    val segments: List<String> = emptyList(),
)

internal data class CategoryOverlap(
    val source: CategoryAuditImpact,
    val target: CategoryAuditImpact,
    val sameName: Boolean,
    val sharedMerchants: List<String>,
)

internal data class MissingCategory(
    val direction: String,
    val hasActiveCategory: Boolean,
    val bills: List<BusinessTransaction>,
    val repeatedMerchants: Int,
)

internal data class CategoryAudit(
    val overlaps: List<CategoryOverlap>,
    val broad: List<CategoryAuditImpact>,
    val missing: List<MissingCategory>,
)

internal fun FoundationRepository.categoryAudit() = combine(
    categories,
    ledger.transactions,
    budget.plans,
    memoryRules.classificationRules,
    combine(memoryRules.categoryAccountPreferences, pinnedExpenseCategories, pinnedIncomeCategories) { accounts, expense, income ->
        accounts.map { it.categoryId } + expense + income
    },
) { categories, transactions, plans, rules, preferences ->
    analyzeCategories(categories, transactions, plans, rules, preferences)
}.flowOn(Dispatchers.Default)

internal fun analyzeCategories(
    categories: List<Category>,
    transactions: List<BusinessTransaction>,
    plans: List<BudgetPlan>,
    rules: List<ClassificationRule>,
    preferences: List<Long>,
): CategoryAudit {
    val byId = categories.associateBy { it.id }
    val active = categories.filter { category ->
        !category.archived && (category.parentId == null || byId[category.parentId]?.archived == false)
    }
    val parentIds = categories.mapNotNull { it.parentId }.toSet()
    val activeParentIds = active.mapNotNull { it.parentId }.toSet()
    val bills = transactions.filter { !it.isDeleted && (it.type == "INCOME" || it.type == "EXPENSE") }
        .sortedWith(compareByDescending<BusinessTransaction> { it.occurredAt }.thenByDescending { it.id })
    val byCategory = bills.groupBy { it.categoryId }
    val budgetIds = mutableMapOf<Long, MutableSet<Long>>()
    plans.forEach { plan ->
        if (plan.scopeType == "CATEGORY" && plan.categoryId != null) {
            categoryIds(plan.categoryId, categories).forEach { id ->
                budgetIds.getOrPut(id) { mutableSetOf() }.add(plan.id)
            }
        }
    }
    val ruleCounts = rules.groupingBy { it.categoryId }.eachCount()
    val preferenceCounts = preferences.groupingBy { it }.eachCount()
    val impacts = active.associate { category ->
        val path = listOfNotNull(category.parentId?.let(byId::get)?.name, category.name).joinToString(" / ")
        category.id to CategoryAuditImpact(category, path, byCategory[category.id].orEmpty(),
            budgetIds[category.id].orEmpty(), ruleCounts[category.id] ?: 0, preferenceCounts[category.id] ?: 0)
    }
    val orderedLeaves = impacts.values.filter { it.category.id !in parentIds }
        .sortedWith(compareByDescending<CategoryAuditImpact> { it.bills.size }.thenBy { it.category.id })
    val names = active.associate { it.id to auditName(it.name) }
    val merchants = orderedLeaves.associate { impact ->
        impact.category.id to impact.bills.mapNotNull { bill ->
            val name = bill.merchant?.trim() ?: return@mapNotNull null
            MemoryRuleMatcher.merchantKey(name)?.let { it to name }
        }.toMap()
    }
    val overlaps = buildList {
        orderedLeaves.forEachIndexed { index, target ->
            for (other in index + 1 until orderedLeaves.size) {
                val source = orderedLeaves[other]
                if (source.category.direction != target.category.direction) continue
                val sourceName = names.getValue(source.category.id)
                val targetName = names.getValue(target.category.id)
                val sameName = sourceName.isNotEmpty() && sourceName == targetName
                val similarName = !isCatchAll(sourceName) && !isCatchAll(targetName) &&
                    (sourceName.commonPrefixWith(targetName).length >= 2 || sourceName.commonSuffixWith(targetName).length >= 2)
                val targetMerchants = merchants.getValue(target.category.id)
                val sourceMerchants = merchants.getValue(source.category.id)
                val shared = sourceMerchants.keys.mapNotNull(targetMerchants::get)
                val commonPattern = shared.size >= 3 && shared.size * 2 >= maxOf(sourceMerchants.size, targetMerchants.size)
                if (commonPattern || (similarName && shared.isNotEmpty()) ||
                    (sameName && (shared.isNotEmpty() || source.category.parentId == target.category.parentId))) {
                    add(CategoryOverlap(source, target, sameName, shared))
                }
            }
        }
    }.sortedWith(compareByDescending<CategoryOverlap> { it.sameName }.thenByDescending { it.sharedMerchants.size })

    val broad = impacts.values.mapNotNull { impact ->
        if (impact.bills.isEmpty()) return@mapNotNull null
        val groups = impact.bills.mapNotNull { MemoryRuleMatcher.merchantKey(it.merchant) }
            .groupingBy { it }.eachCount().filterValues { it >= 3 }.entries.sortedByDescending { it.value }
        val structural = impact.category.id in activeParentIds || isCatchAll(names.getValue(impact.category.id))
        if (!structural && groups.size < 3) return@mapNotNull null
        impact.copy(segments = groups.take(3).map { "${it.key} ${it.value} 笔" })
    }.sortedByDescending { it.bills.size }
    val missing = listOf("EXPENSE", "INCOME").mapNotNull { direction ->
        val valid = active.any { it.direction == direction }
        val unclassified = byCategory[null].orEmpty().filter { it.type == direction }
        if (valid && unclassified.isEmpty()) return@mapNotNull null
        val repeated = unclassified.mapNotNull { MemoryRuleMatcher.merchantKey(it.merchant) }
            .groupingBy { it }.eachCount().count { it.value > 1 }
        MissingCategory(direction, valid, unclassified, repeated)
    }
    return CategoryAudit(overlaps, broad, missing)
}

private fun auditName(name: String): String =
    MemoryRuleMatcher.normalizeMerchantKey(name).orEmpty().filter(Char::isLetterOrDigit)

private fun isCatchAll(name: String): Boolean =
    name.startsWith("其他") || name.startsWith("其它") || name == "杂项" || name == "未分类" ||
        name == "other" || name == "misc" || name == "uncategorized"
