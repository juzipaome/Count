package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationPlatform

data class MemorySuggestion(
    val categoryId: Long? = null,
    val recommendedNote: String? = null,
    val fallbackAccountId: Long? = null,
    val matchedRuleId: Long? = null,
)

class MemoryRuleRepository(
    private val database: LedgerDatabase,
) {
    private val dao = database.memoryRules()
    private val foundationDao = database.foundation()

    val classificationRules = dao.observeClassificationRules()
    val categoryAccountPreferences = dao.observeCategoryAccountPreferences()

    private suspend fun isMemoryEnabledNow(): Boolean =
        FoundationRepository.isAutomationMemoryEnabled(foundationDao.currentSettings())

    private suspend fun isBuiltinLexiconEnabledNow(): Boolean =
        FoundationRepository.isBuiltinCategoryLexiconEnabled(foundationDao.currentSettings())

    suspend fun resolveSuggestionInTransaction(
        direction: String,
        platform: AutomationPlatform?,
        merchant: String?,
        parsedNote: String?,
        itemNames: List<String> = emptyList(),
        existingAccountId: Long? = null,
        existingCategoryId: Long? = null,
        allowRematchCategory: Boolean = true,
    ): MemorySuggestion {
        if (!isMemoryEnabledNow()) return MemorySuggestion()
        if (direction != "EXPENSE" && direction != "INCOME") return MemorySuggestion()

        val categories = foundationDao.allCategoriesList()
        val selectableCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, direction)
        val shouldMatchCategory = allowRematchCategory || existingCategoryId == null
        val match = if (shouldMatchCategory) {
            MemoryRuleMatcher.matchRule(
                direction = direction,
                platform = platform,
                merchant = merchant,
                parsedNote = parsedNote,
                itemNames = itemNames,
                rules = dao.allClassificationRules(),
                selectableCategoryIds = selectableCategoryIds,
            )
        } else {
            null
        }
        val lexiconCategoryId = if (match == null && shouldMatchCategory && isBuiltinLexiconEnabledNow()) {
            BuiltInCategoryLexicon.match(
                direction = direction,
                platform = platform,
                merchant = merchant,
                parsedNote = parsedNote,
                itemNames = itemNames,
                categories = categories,
                selectableCategoryIds = selectableCategoryIds,
            )
        } else {
            null
        }
        val resolvedCategoryId = match?.categoryId
            ?: lexiconCategoryId
            ?: existingCategoryId?.takeIf { it in selectableCategoryIds }
        val fallbackAccountId = if (existingAccountId == null && resolvedCategoryId != null) {
            val activeAccounts = foundationDao.activeAccounts()
            findActivePreferredAccountIdInTransaction(resolvedCategoryId, activeAccounts)
        } else {
            null
        }
        return MemorySuggestion(
            categoryId = resolvedCategoryId,
            recommendedNote = match?.recommendedNote,
            fallbackAccountId = fallbackAccountId,
            matchedRuleId = match?.rule?.id,
        )
    }

    suspend fun activeCategoryAccountPreferenceMapInTransaction(): Map<Long, Long> {
        val activeAccountIds = foundationDao.activeAccounts()
            .filter { it.nature == "ASSET" && !it.archived }
            .mapTo(HashSet()) { it.id }
        if (activeAccountIds.isEmpty()) return emptyMap()
        val categories = foundationDao.allCategoriesList()
        val validCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, "EXPENSE") +
            MemoryRuleMatcher.buildSelectableCategoryIds(categories, "INCOME")
        return dao.allCategoryAccountPreferences()
            .filter { it.categoryId in validCategoryIds && it.accountId in activeAccountIds }
            .associate { it.categoryId to it.accountId }
    }

    suspend fun recordCategoryAccountUsageInTransaction(
        categoryId: Long?,
        accountId: Long?,
        now: Long = System.currentTimeMillis(),
    ) {
        if (!isMemoryEnabledNow()) return
        if (categoryId == null || accountId == null) return
        val category = foundationDao.category(categoryId) ?: return
        if (!isCategorySelectable(category)) return
        val account = foundationDao.account(accountId) ?: return
        if (account.archived || account.nature != "ASSET") return

        val existing = dao.findCategoryAccountPreference(categoryId)
        if (existing?.origin == ClassificationRule.ORIGIN_MANUAL) return
        dao.upsertCategoryAccountPreference(
            CategoryAccountPreference(
                categoryId = categoryId,
                accountId = accountId,
                origin = ClassificationRule.ORIGIN_AUTO,
                updatedAt = now,
            ),
        )
    }

    suspend fun learnFromAutomationTransactionInTransaction(
        direction: String,
        merchant: String?,
        fallbackObservedMerchant: String? = null,
        categoryId: Long?,
        note: String?,
        noteWasEdited: Boolean,
        noteWasAutoGenerated: Boolean,
        noteWasSuggestedByRule: Boolean = false,
        previousNoteBeforeEdit: String? = null,
        accountId: Long?,
        now: Long = System.currentTimeMillis(),
    ) {
        if (!isMemoryEnabledNow()) return
        if (direction != "EXPENSE" && direction != "INCOME") return

        recordCategoryAccountUsageInTransaction(categoryId, accountId, now)
        if (categoryId == null) return

        val category = foundationDao.category(categoryId) ?: return
        if (category.direction != direction || !isCategorySelectable(category)) return

        val learnMerchant = merchant?.trim()?.takeIf(MemoryRuleMatcher::isEligibleAutoLearnMerchant)
            ?: fallbackObservedMerchant?.trim()?.takeIf(MemoryRuleMatcher::isEligibleAutoLearnMerchant)
            ?: return
        val normalizedKey = MemoryRuleMatcher.normalizeMerchantKey(learnMerchant) ?: return

        val existing = dao.findClassificationRuleByKey(
            direction = direction,
            sourcePlatform = null,
            matchType = ClassificationRule.MATCH_EXACT,
            normalizedPattern = normalizedKey,
        )
        if (existing?.origin == ClassificationRule.ORIGIN_MANUAL) return

        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        if (existing == null) {
            val initialPendingNote = if (noteWasEdited && cleanNote != null && !noteWasAutoGenerated) cleanNote else null
            dao.insertClassificationRule(
                ClassificationRule(
                    direction = direction,
                    sourcePlatform = null,
                    matchType = ClassificationRule.MATCH_EXACT,
                    matchPattern = learnMerchant,
                    normalizedPattern = normalizedKey,
                    categoryId = categoryId,
                    recommendedNote = null,
                    pendingNoteCandidate = initialPendingNote,
                    pendingNoteClearCount = 0,
                    origin = ClassificationRule.ORIGIN_AUTO,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            return
        }

        var nextRecommendedNote = existing.recommendedNote?.trim()?.takeIf { it.isNotEmpty() }
        var nextPendingCandidate = existing.pendingNoteCandidate?.trim()?.takeIf { it.isNotEmpty() }
        var nextClearCount = existing.pendingNoteClearCount

        if (noteWasEdited) {
            if (cleanNote != null && !noteWasAutoGenerated) {
                when {
                    cleanNote == nextRecommendedNote -> {
                        nextPendingCandidate = null
                        nextClearCount = 0
                    }
                    cleanNote == nextPendingCandidate -> {
                        nextRecommendedNote = cleanNote
                        nextPendingCandidate = null
                        nextClearCount = 0
                    }
                    else -> {
                        nextPendingCandidate = cleanNote
                        nextClearCount = 0
                    }
                }
            } else if (cleanNote == null && nextRecommendedNote != null &&
                (noteWasSuggestedByRule || previousNoteBeforeEdit?.trim() == nextRecommendedNote)
            ) {
                val updatedClearCount = nextClearCount + 1
                if (updatedClearCount >= 2) {
                    nextRecommendedNote = null
                    nextPendingCandidate = null
                    nextClearCount = 0
                } else {
                    nextPendingCandidate = null
                    nextClearCount = updatedClearCount
                }
            } else {
                nextClearCount = 0
            }
        } else if (nextRecommendedNote != null && cleanNote == nextRecommendedNote) {
            nextClearCount = 0
        }

        dao.updateClassificationRule(
            existing.copy(
                matchPattern = learnMerchant,
                categoryId = categoryId,
                recommendedNote = nextRecommendedNote,
                pendingNoteCandidate = nextPendingCandidate,
                pendingNoteClearCount = nextClearCount,
                updatedAt = now,
            ),
        )
    }

    suspend fun saveManualClassificationRule(
        editingId: Long?,
        direction: String,
        sourcePlatform: String?,
        matchType: String,
        matchPattern: String,
        categoryId: Long,
        recommendedNote: String?,
        now: Long = System.currentTimeMillis(),
    ): Long = database.withTransaction {
        require(direction == "EXPENSE" || direction == "INCOME") { "收支方向无效" }
        val normalizedPlatform = sourcePlatform?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            requireNotNull(AutomationPlatform.fromId(raw)) { "平台无效" }.id
        }
        require(matchType == ClassificationRule.MATCH_EXACT || matchType == ClassificationRule.MATCH_CONTAINS) {
            "匹配方式无效"
        }
        val cleanPattern = matchPattern.trim()
        require(cleanPattern.isNotEmpty()) { "请输入商户或关键词" }
        val normalizedPattern = requireNotNull(MemoryRuleMatcher.normalizeMerchantKey(cleanPattern)) {
            "请输入有效商户或关键词"
        }
        val existingEditing = editingId?.let { id ->
            requireNotNull(dao.classificationRule(id)) { "规则不存在" }
        }
        val category = requireNotNull(foundationDao.category(categoryId)) { "分类不存在" }
        require(category.direction == direction) { "分类方向与规则不匹配" }
        val allowArchivedSame = existingEditing?.categoryId == categoryId
        require(allowArchivedSame || isCategorySelectable(category)) { "请选择启用的分类" }

        val cleanNote = recommendedNote?.trim()?.takeIf { it.isNotEmpty() }
        val duplicate = dao.findClassificationRuleByKey(direction, normalizedPlatform, matchType, normalizedPattern)
        if (duplicate != null && duplicate.id != editingId) {
            if (duplicate.origin == ClassificationRule.ORIGIN_MANUAL) {
                throw IllegalArgumentException("已存在相同条件的手动规则，请直接编辑")
            }
            if (existingEditing == null) {
                dao.updateClassificationRule(
                    duplicate.copy(
                        matchPattern = cleanPattern,
                        categoryId = categoryId,
                        recommendedNote = cleanNote,
                        pendingNoteCandidate = null,
                        pendingNoteClearCount = 0,
                        origin = ClassificationRule.ORIGIN_MANUAL,
                        updatedAt = now,
                    ),
                )
                return@withTransaction duplicate.id
            } else {
                dao.deleteClassificationRule(duplicate.id)
            }
        }

        if (existingEditing == null) {
            dao.insertClassificationRule(
                ClassificationRule(
                    direction = direction,
                    sourcePlatform = normalizedPlatform,
                    matchType = matchType,
                    matchPattern = cleanPattern,
                    normalizedPattern = normalizedPattern,
                    categoryId = categoryId,
                    recommendedNote = cleanNote,
                    pendingNoteCandidate = null,
                    pendingNoteClearCount = 0,
                    origin = ClassificationRule.ORIGIN_MANUAL,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } else {
            dao.updateClassificationRule(
                existingEditing.copy(
                    direction = direction,
                    sourcePlatform = normalizedPlatform,
                    matchType = matchType,
                    matchPattern = cleanPattern,
                    normalizedPattern = normalizedPattern,
                    categoryId = categoryId,
                    recommendedNote = cleanNote,
                    pendingNoteCandidate = null,
                    pendingNoteClearCount = 0,
                    origin = ClassificationRule.ORIGIN_MANUAL,
                    updatedAt = now,
                ),
            )
            existingEditing.id
        }
    }

    suspend fun deleteClassificationRule(id: Long) = database.withTransaction {
        dao.deleteClassificationRule(id)
    }

    suspend fun restoreClassificationRule(rule: ClassificationRule) = database.withTransaction {
        requireNotNull(foundationDao.category(rule.categoryId)) { "原分类不存在，无法恢复规则" }
        if (dao.classificationRule(rule.id) != null) return@withTransaction
        val duplicate = dao.findClassificationRuleByKey(
            direction = rule.direction,
            sourcePlatform = rule.sourcePlatform,
            matchType = rule.matchType,
            normalizedPattern = rule.normalizedPattern,
        )
        check(duplicate == null) { "已存在相同匹配规则，无法恢复" }
        dao.insertClassificationRule(rule)
    }

    suspend fun saveManualCategoryAccountPreference(
        categoryId: Long,
        accountId: Long,
        now: Long = System.currentTimeMillis(),
    ) = database.withTransaction {
        val category = requireNotNull(foundationDao.category(categoryId)) { "分类不存在" }
        val existing = dao.findCategoryAccountPreference(categoryId)
        require(existing?.categoryId == categoryId || isCategorySelectable(category)) { "请选择启用的分类" }
        val account = requireNotNull(foundationDao.account(accountId)) { "账户不存在" }
        require(account.nature == "ASSET" && !account.archived) { "请选择启用的资产账户" }
        dao.upsertCategoryAccountPreference(
            CategoryAccountPreference(
                categoryId = categoryId,
                accountId = accountId,
                origin = ClassificationRule.ORIGIN_MANUAL,
                updatedAt = now,
            ),
        )
    }

    suspend fun deleteCategoryAccountPreference(categoryId: Long) = database.withTransaction {
        dao.deleteCategoryAccountPreference(categoryId)
    }

    suspend fun restoreCategoryAccountPreference(preference: CategoryAccountPreference) = database.withTransaction {
        requireNotNull(foundationDao.category(preference.categoryId)) { "原分类不存在，无法恢复常用账户" }
        val account = requireNotNull(foundationDao.account(preference.accountId)) { "原账户不存在，无法恢复常用账户" }
        require(account.nature == "ASSET") { "原账户不可用，无法恢复常用账户" }
        check(dao.findCategoryAccountPreference(preference.categoryId) == null) { "该分类已设置新的常用账户，无法恢复" }
        dao.upsertCategoryAccountPreference(preference)
    }

    suspend fun clearRules(includeManual: Boolean) = database.withTransaction {
        if (includeManual) {
            dao.deleteAllClassificationRules()
            dao.deleteAllCategoryAccountPreferences()
        } else {
            dao.deleteClassificationRulesByOrigin(ClassificationRule.ORIGIN_AUTO)
            dao.deleteCategoryAccountPreferencesByOrigin(ClassificationRule.ORIGIN_AUTO)
        }
    }

    private suspend fun findActivePreferredAccountIdInTransaction(
        categoryId: Long,
        activeAccounts: List<Account>,
    ): Long? {
        val pref = dao.findCategoryAccountPreference(categoryId) ?: return null
        return pref.accountId.takeIf { id -> activeAccounts.any { !it.archived && it.nature == "ASSET" && it.id == id } }
    }

    private suspend fun isCategorySelectable(category: Category): Boolean {
        if (category.archived) return false
        val parentId = category.parentId ?: return true
        val parent = foundationDao.category(parentId) ?: return false
        return !parent.archived && parent.parentId == null && parent.direction == category.direction
    }
}
