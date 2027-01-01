package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import org.json.JSONArray
import org.json.JSONObject

data class MemorySuggestion(
    val categoryId: Long? = null,
    val recommendedNote: String? = null,
    val fallbackAccountId: Long? = null,
    val matchedRuleId: Long? = null,
)

data class HabitSettings(val categories: Boolean, val accounts: Boolean, val excluded: Set<String>)

data class HabitExample(val date: String, val description: String, val categoryId: Long?, val accountId: Long?)

data class LearnedHabit(val merchant: String, val categoryId: Long?, val accountId: Long?, val examples: List<HabitExample>) {
    val sampleCount get() = examples.size
}

class MemoryRuleRepository(
    private val database: LedgerDatabase,
) {
    private val dao = database.memoryRules()
    private val foundationDao = database.foundation()

    val classificationRules = dao.observeClassificationRules()
    val categoryAccountPreferences = dao.observeCategoryAccountPreferences()
    val habitSettings: Flow<HabitSettings> = foundationDao.settings()
        .map { readHabitSettings(JSONObject(it ?: "{}")) }
        .distinctUntilChanged()
    @OptIn(ExperimentalCoroutinesApi::class)
    val categoryAccountSuggestions = database.invalidationTracker.createFlow(
        "category_account_preference", "app_settings",
        "business_transaction", "account_entry", "category", "account",
    ).mapLatest { database.withTransaction { activeCategoryAccountPreferenceMapInTransaction() } }

    suspend fun updateHabitSettings(change: (HabitSettings) -> HabitSettings) = database.withTransaction {
        val settings = JSONObject(foundationDao.currentSettings() ?: "{}")
        val value = change(readHabitSettings(settings))
        val excluded = value.excluded.mapNotNull { raw ->
            raw.trim().takeIf { MemoryRuleMatcher.merchantKey(it) != null }
        }.distinctBy(MemoryRuleMatcher::merchantKey)
        settings.put(HABIT_CATEGORIES, value.categories)
        settings.put(HABIT_ACCOUNTS, value.accounts)
        settings.put(HABIT_EXCLUDED, JSONArray(excluded))
        saveHabitJson(settings)
    }

    suspend fun forgetMerchant(merchant: String) = database.withTransaction {
        val key = MemoryRuleMatcher.merchantKey(merchant)
        require(key != null || merchant.isBlank()) { "请输入有效商户" }
        val settings = JSONObject(foundationDao.currentSettings() ?: "{}")
        val cutoffs = settings.optJSONObject(MERCHANT_FORGOTTEN_THROUGH) ?: JSONObject()
        val storedKey = key.orEmpty()
        cutoffs.put(storedKey, maxOf(cutoffs.optLong(storedKey), dao.lastTransactionId()))
        settings.put(MERCHANT_FORGOTTEN_THROUGH, cutoffs)
        saveHabitJson(settings)
        dao.allClassificationRules().filter {
            it.origin == ClassificationRule.ORIGIN_AUTO && it.matchType == ClassificationRule.MATCH_EXACT &&
                it.normalizedPattern == storedKey
        }.forEach { dao.deleteClassificationRule(it.id) }
    }

    suspend fun learnedHabits(): List<LearnedHabit> = database.withTransaction {
        val settings = JSONObject(foundationDao.currentSettings() ?: "{}")
        val history = readHistory("EXPENSE", settings, withProducts = true, allMerchants = true) +
            readHistory("INCOME", settings, withProducts = true, allMerchants = true)
        val categories = foundationDao.allCategoriesList()
        val validCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, "EXPENSE") +
            MemoryRuleMatcher.buildSelectableCategoryIds(categories, "INCOME")
        val activeAccountIds = activeAssetAccountIds()
        history.filter { it.categoryWeight > 0 || it.accountWeight > 0 }
            .groupBy { it.merchant }
            .map { (_, rows) ->
                val recent = rows.sortedWith(compareByDescending<HistoryEvidence> { it.occurredAt }.thenByDescending { it.id })
                LearnedHabit(
                    merchant = recent.first().merchantLabel.orEmpty(),
                    categoryId = historyCategory(recent, validCategoryIds, platform = null, preferPlatform = false),
                    accountId = historyAccount(recent, activeAccountIds),
                    examples = recent.map { row ->
                        val date = java.time.Instant.ofEpochMilli(row.occurredAt)
                            .atOffset(java.time.ZoneOffset.ofTotalSeconds(row.utcOffsetMin * 60)).toLocalDate()
                        HabitExample(date.toString(), row.description,
                            row.categoryId.takeIf { row.categoryWeight > 0 },
                            row.accountId.takeIf { row.accountWeight > 0 })
                    },
                )
            }
            .sortedWith(compareByDescending<LearnedHabit> { it.sampleCount }.thenBy { it.merchant })
    }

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
        val settingsJson = foundationDao.currentSettings()
        if (!FoundationRepository.isAutomationMemoryEnabled(settingsJson)) return MemorySuggestion()
        if (direction != "EXPENSE" && direction != "INCOME") return MemorySuggestion()

        val settings = JSONObject(settingsJson ?: "{}")
        val habits = readHabitSettings(settings)
        if (!habits.categories && !habits.accounts) return MemorySuggestion()
        val categories = foundationDao.allCategoriesList()
        val selectableCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, direction)
        val shouldMatchCategory = habits.categories && (allowRematchCategory || existingCategoryId == null)
        val match = if (shouldMatchCategory) {
            MemoryRuleMatcher.matchRule(
                direction = direction,
                platform = platform,
                merchant = merchant,
                parsedNote = parsedNote,
                itemNames = itemNames,
                rules = dao.manualClassificationRules(direction),
                selectableCategoryIds = selectableCategoryIds,
            )
        } else {
            null
        }
        val productKeys = MemoryRuleMatcher.productKeys(itemNames)
        val merchantKey = MemoryRuleMatcher.merchantKey(merchant)
        val canLearnForMerchant = merchantKey == null || merchantKey !in habitExcludedKeys(habits)
        val noteKey = MemoryRuleMatcher.merchantKey(parsedNote)?.takeIf { it != merchantKey }
        val canMatchHistory = merchantKey != null || noteKey != null || productKeys.isNotEmpty()
        val needsHistory = match == null && shouldMatchCategory && canMatchHistory ||
            habits.accounts && existingAccountId == null && (canMatchHistory || existingCategoryId != null || match != null)
        val history = if (canLearnForMerchant && needsHistory) {
            readHistory(direction, settings, withProducts = productKeys.isNotEmpty(), focus = merchantKey)
        } else {
            emptyList()
        }
        val productHistory = history.filter { row ->
            productKeys.any(row.products::contains)
        }
        val merchantHistory = history.filter { row -> merchantKey != null && merchantKey == row.merchant }
        val noteHistory = history.filter { row -> noteKey != null && noteKey == row.note }
        fun lexicon(merchant: String?, note: String?, items: List<String>): Long? =
            BuiltInCategoryLexicon.match(
                direction = direction,
                platform = platform,
                merchant = merchant,
                parsedNote = note,
                itemNames = items,
                categories = categories,
                selectableCategoryIds = selectableCategoryIds,
            )
        val learnedCategoryId = if (canLearnForMerchant && match == null && shouldMatchCategory) {
            val useLexicon = FoundationRepository.isBuiltinCategoryLexiconEnabled(settingsJson)
            historyCategory(productHistory, selectableCategoryIds, platform)
                ?: productKeys.takeIf { useLexicon && it.isNotEmpty() }?.let { lexicon(null, null, it.toList()) }
                ?: historyCategory(noteHistory, selectableCategoryIds, platform)
                ?: (if (productKeys.isEmpty()) historyCategory(merchantHistory, selectableCategoryIds, platform) else null)
                ?: if (useLexicon && productKeys.isEmpty()) lexicon(merchant, parsedNote, emptyList()) else null
        } else {
            null
        }
        val resolvedCategoryId = match?.categoryId
            ?: learnedCategoryId
            ?: existingCategoryId?.takeIf { it in selectableCategoryIds }
        val fallbackAccountId = if (habits.accounts && existingAccountId == null) {
            val activeAccountIds = activeAssetAccountIds()
            val manualAccountId = resolvedCategoryId?.let { dao.findCategoryAccountPreference(it) }
                ?.takeIf { it.origin == ClassificationRule.ORIGIN_MANUAL && it.accountId in activeAccountIds }
                ?.accountId
            val categoryHistory = history.filter { resolvedCategoryId != null && it.categoryId == resolvedCategoryId }
            manualAccountId
                ?: historyAccount(productHistory.filter { it.platform == platform }, activeAccountIds)
                ?: historyAccount(merchantHistory.filter { it.platform == platform }, activeAccountIds)
                ?: historyAccount(merchantHistory, activeAccountIds)
                ?: historyAccount(categoryHistory.filter { it.platform == platform }, activeAccountIds)
                ?: historyAccount(categoryHistory, activeAccountIds)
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
        val settingsJson = foundationDao.currentSettings()
        if (!FoundationRepository.isAutomationMemoryEnabled(settingsJson)) return emptyMap()
        val settings = JSONObject(settingsJson ?: "{}")
        if (!readHabitSettings(settings).accounts) return emptyMap()
        val activeAccountIds = activeAssetAccountIds()
        if (activeAccountIds.isEmpty()) return emptyMap()
        val categories = foundationDao.allCategoriesList()
        val validCategoryIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, "EXPENSE") +
            MemoryRuleMatcher.buildSelectableCategoryIds(categories, "INCOME")
        val fixed = dao.allCategoryAccountPreferences()
            .filter {
                it.origin == ClassificationRule.ORIGIN_MANUAL &&
                    it.categoryId in validCategoryIds && it.accountId in activeAccountIds
            }
            .associate { it.categoryId to it.accountId }
        val history = readHistory("EXPENSE", settings) + readHistory("INCOME", settings)
        val learned = history.filter { it.categoryId in validCategoryIds && it.categoryId !in fixed }
            .groupBy { requireNotNull(it.categoryId) }
            .mapNotNull { (id, rows) -> historyAccount(rows, activeAccountIds)?.let { id to it } }
            .toMap()
        return learned + fixed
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
        now: Long = System.currentTimeMillis(),
    ) {
        val settingsJson = foundationDao.currentSettings()
        if (!FoundationRepository.isAutomationMemoryEnabled(settingsJson)) return
        if (direction != "EXPENSE" && direction != "INCOME") return

        if (categoryId == null) return

        val category = foundationDao.category(categoryId) ?: return
        if (category.direction != direction || !isCategorySelectable(category)) return

        val learnMerchant = merchant?.trim()?.takeIf(MemoryRuleMatcher::isEligibleAutoLearnMerchant)
            ?: fallbackObservedMerchant?.trim()?.takeIf(MemoryRuleMatcher::isEligibleAutoLearnMerchant)
            ?: return
        val normalizedKey = MemoryRuleMatcher.normalizeMerchantKey(learnMerchant) ?: return
        if (normalizedKey in habitExcludedKeys(readHabitSettings(JSONObject(settingsJson ?: "{}")))) return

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
        require(allowArchivedSame || isCategorySelectable(category)) { "请选择启用的二级分类（无二级分类时可选一级分类）" }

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
        require(existing?.categoryId == categoryId || isCategorySelectable(category)) { "请选择启用的二级分类（无二级分类时可选一级分类）" }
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
        val settings = JSONObject(foundationDao.currentSettings() ?: "{}")
        val forgottenThrough = maxOf(settings.optLong(FORGOTTEN_THROUGH), dao.lastTransactionId())
        settings.put(FORGOTTEN_THROUGH, forgottenThrough)
        settings.remove(MERCHANT_FORGOTTEN_THROUGH)
        saveHabitJson(settings)
        if (includeManual) {
            dao.deleteAllClassificationRules()
            dao.deleteAllCategoryAccountPreferences()
        } else {
            dao.deleteClassificationRulesByOrigin(ClassificationRule.ORIGIN_AUTO)
            dao.deleteCategoryAccountPreferencesByOrigin(ClassificationRule.ORIGIN_AUTO)
        }
    }

    private suspend fun activeAssetAccountIds(): Set<Long> = foundationDao.activeAccounts()
        .filter { !it.archived && it.nature == "ASSET" }
        .mapTo(HashSet()) { it.id }

    private fun readHabitSettings(settings: JSONObject): HabitSettings {
        val storedExcluded = settings.optJSONArray(HABIT_EXCLUDED) ?: JSONArray()
        val excluded = (0 until storedExcluded.length()).mapNotNull { storedExcluded.opt(it) as? String }.toSet()
        return HabitSettings(
            categories = settings.optBoolean(HABIT_CATEGORIES, true),
            accounts = settings.optBoolean(HABIT_ACCOUNTS, true),
            excluded = excluded,
        )
    }

    private fun habitExcludedKeys(habits: HabitSettings): Set<String> =
        habits.excluded.mapNotNull(MemoryRuleMatcher::merchantKey).toSet()

    private suspend fun saveHabitJson(settings: JSONObject) =
        foundationDao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))

    private suspend fun readHistory(
        direction: String,
        settings: JSONObject,
        withProducts: Boolean = false,
        focus: String? = null,
        allMerchants: Boolean = false,
    ): List<HistoryEvidence> {
        val cutoff = settings.optLong(FORGOTTEN_THROUGH)
        val merchantCutoffs = settings.optJSONObject(MERCHANT_FORGOTTEN_THROUGH)
        val excludedKeys = habitExcludedKeys(readHabitSettings(settings))
        val recent = dao.recentHistory(direction, cutoff)
        val rows = if (recent.size < 120 || (!allMerchants && focus == null) ||
            (!allMerchants && recent.count { MemoryRuleMatcher.merchantKey(it.merchant) == focus } >= 8)) recent else {
            // Normalize in Kotlin so full-width names and whitespace use the same rules as live drafts.
            // Fetch recognition payloads only for the matched merchants, never for the whole ledger.
            val ids = mutableMapOf<String, MutableList<Long>>()
            val index = if (allMerchants || focus == null) dao.merchantIndex(direction, cutoff) else {
                val floor = maxOf(cutoff, merchantCutoffs?.optLong(focus) ?: 0L)
                val names = dao.distinctMerchants(direction, floor).filter { MemoryRuleMatcher.merchantKey(it) == focus }
                when {
                    names.isEmpty() -> emptyList()
                    names.size <= 500 -> dao.focusedHistory(direction, floor, names)
                    else -> dao.merchantIndex(direction, floor)
                }
            }
            val normalized = mutableMapOf<String, String?>()
            for (row in index) {
                val key = normalized.getOrPut(row.merchant) { MemoryRuleMatcher.merchantKey(row.merchant) } ?: continue
                if ((!allMerchants && key != focus) || key in excludedKeys ||
                    row.id <= (merchantCutoffs?.optLong(key) ?: 0L)) continue
                val bucket = ids.getOrPut(key) { mutableListOf() }
                if (bucket.size < 12) bucket.add(row.id)
                if (!allMerchants && bucket.size == 12) break
            }
            val existing = recent.mapTo(hashSetOf()) { it.id }
            val extra = ids.values.filter { it.size >= 3 }.flatten().filterNot { it in existing }
                .chunked(500).flatMap { dao.historyForMerchants(direction, it) }
            (recent + extra).sortedWith(compareByDescending<MemoryHistoryRow> { it.occurredAt }.thenByDescending { it.id })
        }
        val productsById = if (withProducts && rows.isNotEmpty()) {
            rows.chunked(500).flatMap { chunk -> dao.recentHistoryProducts(chunk.map { it.id }) }.groupBy { it.transactionId }
        } else {
            emptyMap()
        }
        return rows.mapNotNull { row ->
            val payload = AutomationDraftPayload.fromJsonOrNull(row.parsedJson)
            val merchantLabel = sequenceOf(row.merchant, payload?.merchant, payload?.observedMerchantForLearning)
                .filterNotNull().firstOrNull(MemoryRuleMatcher::isEligibleAutoLearnMerchant)?.trim()
            val merchant = MemoryRuleMatcher.merchantKey(merchantLabel)
            val merchantCutoff = merchantCutoffs?.optLong(merchant.orEmpty()) ?: 0L
            if (row.id <= merchantCutoff || (merchant != null && merchant in excludedKeys)) {
                return@mapNotNull null
            }
            val editedFields = payload?.editedFields.orEmpty()
            val learnedCategory = when {
                row.source == "MANUAL" -> 2
                row.source != "AUTOMATION" -> 1
                payload == null -> 0
                DraftFieldKeys.CATEGORY in editedFields || row.categoryId != payload.categoryId -> 2
                payload.categorySuggestedByMemory || payload.aiCategory -> 0
                else -> 1
            }
            val learnedAccount = when {
                row.source == "MANUAL" -> 2
                row.source != "AUTOMATION" -> 1
                payload == null -> 0
                DraftFieldKeys.ACCOUNT in editedFields || row.accountId != payload.accountId -> 2
                payload.accountSuggestedByMemory || payload.aiAccount -> 0
                else -> 2
            }
            val items = productsById[row.id]?.map { it.productName }.orEmpty()
            val observedItems = if (withProducts && DraftFieldKeys.ITEMS !in editedFields) {
                payload?.items.orEmpty().take(12).map { it.name }
            } else {
                emptyList()
            }
            val note = row.note.takeUnless { payload?.noteAutoGenerated == true && it == payload.note }
            HistoryEvidence(
                id = row.id,
                occurredAt = row.occurredAt,
                categoryId = row.categoryId,
                categoryWeight = learnedCategory,
                accountId = row.accountId,
                accountWeight = learnedAccount,
                platform = AutomationPlatform.fromPackage(row.sourcePackage),
                merchant = merchant,
                merchantLabel = merchantLabel,
                note = MemoryRuleMatcher.merchantKey(note)?.takeIf { it != merchant },
                utcOffsetMin = row.utcOffsetMin,
                description = (items + observedItems).distinct().joinToString("、").ifBlank { note.orEmpty() },
                products = MemoryRuleMatcher.productKeys(items + observedItems),
            )
        }
    }

    private fun historyCategory(
        rows: List<HistoryEvidence>,
        selectableIds: Set<Long>,
        platform: AutomationPlatform?,
        preferPlatform: Boolean = true,
    ): Long? {
        val eligible = rows.asSequence()
            .filter { it.categoryWeight > 0 && it.categoryId != null && it.categoryId in selectableIds }
        fun choices(history: Sequence<HistoryEvidence>) =
            history.map { requireNotNull(it.categoryId) to it.categoryWeight }
        val fromPlatform = if (preferPlatform) {
            MemoryRuleMatcher.consistentHistoryChoice(choices(eligible.filter { it.platform == platform }))
        } else {
            null
        }
        return fromPlatform ?: MemoryRuleMatcher.consistentHistoryChoice(choices(eligible))
    }

    private fun historyAccount(rows: List<HistoryEvidence>, activeIds: Set<Long>): Long? =
        MemoryRuleMatcher.consistentHistoryChoice(
            rows.asSequence()
                .filter { it.accountWeight > 0 && it.accountId != null && it.accountId in activeIds }
                .map { requireNotNull(it.accountId) to it.accountWeight },
        )

    private data class HistoryEvidence(
        val id: Long,
        val occurredAt: Long,
        val categoryId: Long?,
        val categoryWeight: Int,
        val accountId: Long?,
        val accountWeight: Int,
        val platform: AutomationPlatform?,
        val merchant: String?,
        val merchantLabel: String?,
        val note: String?,
        val products: Set<String>,
        val utcOffsetMin: Int,
        val description: String,
    )

    private companion object {
        const val FORGOTTEN_THROUGH = "automationMemoryForgottenThroughTransactionId"
        const val MERCHANT_FORGOTTEN_THROUGH = "automationMemoryMerchantForgottenThrough"
        const val HABIT_CATEGORIES = "automationHabitCategories"
        const val HABIT_ACCOUNTS = "automationHabitAccounts"
        const val HABIT_EXCLUDED = "automationHabitExcluded"
    }

    private suspend fun isCategorySelectable(category: Category): Boolean {
        if (category.archived) return false
        val parentId = category.parentId ?: return !foundationDao.hasActiveChildCategories(category.id)
        val parent = foundationDao.category(parentId) ?: return false
        return !parent.archived && parent.parentId == null && parent.direction == category.direction
    }
}
