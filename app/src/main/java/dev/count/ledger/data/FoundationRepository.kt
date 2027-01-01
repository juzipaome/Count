package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationAlertMode
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.core.Money
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

class FoundationRepository(private val database: LedgerDatabase) {
    private val dao = database.foundation()
    val ledger = LedgerRepository(database)
    val memoryRules = MemoryRuleRepository(database)
    val recognition = RecognitionRepository(database, ledger, this)
    val budget = BudgetRepository(database)
    val statistics = StatisticsRepository(database, budget)
    val recurringRules = dao.recurringRules()
    val recurring = RecurringExecution(database, ledger)

    suspend fun saveRecurringRule(rule: RecurringRule): Unit = database.withTransaction {
        val previous = dao.latestRule(rule.id)
        check((previous?.revision ?: 0L) == rule.revision && previous?.status != "STOPPED") {
            "规则已变更，请重新打开"
        }
        if (rule.status == "STOPPED" || (rule.status == "PAUSED" && previous?.status != "PAUSED")) {
            require(previous != null && rule == previous.copy(status = rule.status, nextDay = rule.nextDay)) { "暂停或停用时不能修改规则" }
        } else {
            require(LocalDate.ofEpochDay(rule.startDay).year in 1900..2100) { "起始日超出范围" }
            require(rule.amountMinor > 0) { "金额必须大于零" }
            require(dao.account(rule.accountId)?.let { !it.archived && it.nature == "ASSET" } == true) { "请选择可用账户" }
            if (rule.direction == "TRANSFER") {
                require(rule.categoryId == null) { "转账无需分类" }
                require(rule.accountId != rule.toAccountId) { "转出和转入账户不能相同" }
                require(rule.toAccountId?.let { dao.account(it) }?.let { !it.archived && it.nature == "ASSET" } == true) {
                    "请选择可用转入账户"
                }
            } else require(rule.toAccountId == null && rule.categoryId in MemoryRuleMatcher.buildSelectableCategoryIds(dao.allCategoriesList(), rule.direction)) {
                "请选择可用分类"
            }
        }
        val today = LocalDate.now()
        if (previous?.status == "ACTIVE") recurring.collectMissed(previous, today)
        val account = dao.account(rule.accountId)
        val category = rule.categoryId?.let { dao.category(it) }
        val statusChange = previous != null && previous.status != rule.status
        val updated = rule.copy(
            revision = Math.incrementExact(rule.revision),
            effectiveDay = today.toEpochDay(),
            accountVersion = if (statusChange) previous.accountVersion else account?.version,
            toAccountVersion = if (statusChange) previous.toAccountVersion else rule.toAccountId?.let { dao.account(it)?.version },
            categoryName = if (statusChange) previous.categoryName else category?.name,
            categoryParentId = if (statusChange) previous.categoryParentId else category?.parentId,
        )
        var next = updated.nextDate(today)
        while (next != null && dao.hasOccurrence(rule.id, next.toEpochDay(), updated.period(next))) {
            next = updated.nextDate(next.plusDays(1))
        }
        dao.insertRule(updated.copy(nextDay = next?.toEpochDay()))
    }

    val accounts = dao.accounts()
    val categories = dao.categories()
    val tags = dao.tags()
    val billLocationSettings = dao.settings().map(::readBillLocationSettings)

    suspend fun billLocationEnabled(setting: BillLocationSetting): Boolean =
        setting in readBillLocationSettings(dao.currentSettings())

    suspend fun setBillLocationEnabled(setting: BillLocationSetting, enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(setting.key, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    private fun readBillLocationSettings(json: String?): Set<BillLocationSetting> {
        val settings = JSONObject(json ?: "{}")
        return BillLocationSetting.entries.filter { settings.optBoolean(it.key, false) }.toSet()
    }

    suspend fun aiConfig() = dev.count.ledger.ai.AiConfig.read(
        JSONObject(dao.currentSettings() ?: "{}").optJSONObject("aiService"),
    )

    suspend fun saveAiConfig(config: dev.count.ledger.ai.AiConfig) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}").put("aiService", config.asJson())
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    val amountsHidden = dao.settings().map { json -> JSONObject(json ?: "{}").optBoolean("amounts_hidden", false) }
    val automationMasterEnabled: Flow<Boolean> = dao.settings().map(::readAutomationMasterEnabled)
    val selectedAutomationPlatforms: Flow<Set<AutomationPlatform>> = dao.settings().map(::readSelectedPlatforms)
    val enabledAutomationPlatforms: Flow<Set<AutomationPlatform>> = dao.settings().map(::readEnabledPlatforms)
    val weChatAutoRecordEnabled = enabledAutomationPlatforms.map { AutomationPlatform.WECHAT in it }
    val weChatHistoryDetailEnabled = dao.settings().map { json -> JSONObject(json ?: "{}").optBoolean(WECHAT_HISTORY_DETAIL_KEY, true) }
    val automationAlertMode: Flow<AutomationAlertMode> = dao.settings().map(::readAutomationAlertMode)
    val automationMemoryEnabled: Flow<Boolean> = dao.settings().map { json ->
        JSONObject(json ?: "{}").optBoolean(AUTO_MEMORY_ENABLED_KEY, true)
    }
    val builtinCategoryLexiconEnabled: Flow<Boolean> = dao.settings().map(::isBuiltinCategoryLexiconEnabled)
    val autoChannelTagEnabled: Flow<Boolean> = dao.settings().map { json ->
        JSONObject(json ?: "{}").optBoolean(AUTO_CHANNEL_TAG_ENABLED_KEY, true)
    }
    val homeBillCount = dao.settings().map { json ->
        val settings = JSONObject(json ?: "{}")
        (settings.opt("home_bill_count") as? Int)?.takeIf { it in homeBillCounts } ?: 5
    }
    val frequentExpenseCategories = dao.frequentCategoryIds("EXPENSE")
    val frequentIncomeCategories = dao.frequentCategoryIds("INCOME")
    val pinnedExpenseCategories = dao.settings().map { json ->
        readPinnedCategoryIds(json, "pinned_expense_categories").toSet()
    }
    val pinnedIncomeCategories = dao.settings().map { json ->
        readPinnedCategoryIds(json, "pinned_income_categories").toSet()
    }
    val pinnedHomeBudgetId = dao.settings().map(::readPinnedHomeBudgetId)
    val showHomeBudget = dao.settings().map(::readShowHomeBudget)

    fun observeRecentBackups(limit: Int = 20): Flow<List<BackupMetadata>> =
        database.backup().observeRecent(limit)

    suspend fun openLedger() {
        dao.currentSettings()
    }

    suspend fun enabledAutomationPlatformsNow(): Set<AutomationPlatform> =
        readEnabledPlatforms(dao.currentSettings())

    suspend fun isPlatformAutoRecordEnabled(platform: AutomationPlatform): Boolean =
        platform in enabledAutomationPlatformsNow()

    suspend fun setPlatformAutoRecordEnabled(platform: AutomationPlatform, enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(platform.settingsKey, enabled)
        if (enabled) {
            settings.put(AUTO_RECORD_MASTER_ENABLED_KEY, true)
        }
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun setAutomationMasterEnabled(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(AUTO_RECORD_MASTER_ENABLED_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun isWeChatAutoRecordEnabled(): Boolean =
        isPlatformAutoRecordEnabled(AutomationPlatform.WECHAT)

    suspend fun setWeChatAutoRecordEnabled(enabled: Boolean) =
        setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, enabled)

    suspend fun isWeChatHistoryDetailEnabled(): Boolean =
        JSONObject(dao.currentSettings() ?: "{}").optBoolean(WECHAT_HISTORY_DETAIL_KEY, true)

    suspend fun setWeChatHistoryDetailEnabled(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(WECHAT_HISTORY_DETAIL_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun automationAlertModeNow(): AutomationAlertMode =
        readAutomationAlertMode(dao.currentSettings())

    suspend fun setAutomationAlertMode(mode: AutomationAlertMode) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(AUTOMATION_ALERT_MODE_KEY, mode.storageValue)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun isAutomationMemoryEnabledNow(): Boolean =
        JSONObject(dao.currentSettings() ?: "{}").optBoolean(AUTO_MEMORY_ENABLED_KEY, true)

    suspend fun setAutomationMemoryEnabled(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(AUTO_MEMORY_ENABLED_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun setBuiltinCategoryLexiconEnabled(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(BUILTIN_CATEGORY_LEXICON_ENABLED_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun isAutoChannelTagEnabledNow(): Boolean =
        JSONObject(dao.currentSettings() ?: "{}").optBoolean(AUTO_CHANNEL_TAG_ENABLED_KEY, true)

    suspend fun setAutoChannelTagEnabled(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(AUTO_CHANNEL_TAG_ENABLED_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun setAmountsHidden(hidden: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put("amounts_hidden", hidden)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun setHomeBillCount(count: Int) = database.withTransaction {
        require(count in homeBillCounts) { "首页显示条数无效" }
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put("home_bill_count", count)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun setPinnedHomeBudgetId(planId: Long?) = database.withTransaction {
        if (planId != null) validateActiveBudgetForHome(planId)
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        if (planId == null) settings.remove(PINNED_HOME_BUDGET_KEY)
        else settings.put(PINNED_HOME_BUDGET_KEY, planId)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun togglePinnedHomeBudget(planId: Long) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        val current = readPinnedHomeBudgetId(settings.toString())
        if (current == planId) {
            settings.remove(PINNED_HOME_BUDGET_KEY)
        } else {
            validateActiveBudgetForHome(planId)
            settings.put(PINNED_HOME_BUDGET_KEY, planId)
        }
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun clearPinnedHomeBudgetIfMatches(planId: Long) = database.withTransaction {
        clearPinnedHomeBudgetInTransaction(dao, planId)
    }

    suspend fun setShowHomeBudget(enabled: Boolean) = database.withTransaction {
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        settings.put(SHOW_HOME_BUDGET_KEY, enabled)
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    private suspend fun validateActiveBudgetForHome(planId: Long) {
        val plan = requireNotNull(database.budget().allPlans().firstOrNull { it.id == planId }) { "预算不存在" }
        require(!plan.archived) { "只能固定进行中的预算" }
        val date = budget.today.value.toString()
        val hasActivePeriod = database.budget().planPeriods(planId).map { it.checked() }
            .any { it.startDate <= date && date < it.endDate }
        require(hasActivePeriod) { "只能固定当前生效的预算" }
    }

    suspend fun toggleCategoryPinned(direction: String, categoryId: Long) = database.withTransaction {
        require(direction == "EXPENSE" || direction == "INCOME") { "分类方向无效" }
        val key = if (direction == "EXPENSE") "pinned_expense_categories" else "pinned_income_categories"
        val settings = JSONObject(dao.currentSettings() ?: "{}")
        val ids = readPinnedCategoryIds(settings.toString(), key).toMutableList()
        if (!ids.remove(categoryId)) {
            val category = requireNotNull(dao.category(categoryId)) { "分类不存在" }
            require(category.direction == direction && !category.archived &&
                (category.parentId == null || dao.category(category.parentId)?.archived == false)) { "请选择启用的分类" }
            require(category.parentId != null || !dao.hasActiveChildCategories(category.id)) {
                "该分类下有二级分类，请固定具体的二级分类"
            }
            val iterator = ids.iterator()
            while (iterator.hasNext()) {
                val pinned = dao.category(iterator.next())
                if (pinned == null || pinned.archived ||
                    (pinned.parentId != null && dao.category(pinned.parentId)?.archived != false) ||
                    (pinned.parentId == null && dao.hasActiveChildCategories(pinned.id))) iterator.remove()
            }
            require(ids.size < 7) { "最多固定7个常用分类，请先取消固定其他分类" }
            ids.add(categoryId)
        }
        settings.put(key, org.json.JSONArray(ids))
        dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
    }

    suspend fun saveAccount(original: Account?, name: String, type: String,
                            openingText: String, openingDate: String, icon: String?, sort: Int,
                            preserveOpening: Boolean = false): Long = database.withTransaction {
        require(name.isNotBlank()) { "请填写账户名称" }
        require(type in accountTypes) { "第一版只支持资产账户" }
        if (original == null) {
            val amount = Money.parse(openingText)
            val date = try { LocalDate.parse(openingDate) } catch (error: java.time.DateTimeException) {
                throw IllegalArgumentException("期初日期请使用 YYYY-MM-DD", error)
            }
            val at = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            dao.insertAccount(Account(name = name.trim(), accountType = type,
                openingMinor = amount, openingAt = at, iconKey = icon, sortOrder = sort))
        } else {
            require(original.nature == "ASSET") { "不支持负债账户" }
            val current = requireNotNull(dao.account(original.id)) { "账户不存在" }
            val amount: Long
            val at: Long
            if (preserveOpening) {
                amount = current.openingMinor
                at = current.openingAt
            } else {
                amount = Money.parse(openingText)
                val date = try { LocalDate.parse(openingDate) } catch (error: java.time.DateTimeException) {
                    throw IllegalArgumentException("期初日期请使用 YYYY-MM-DD", error)
                }
                at = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
            val lockedOpening = "账户已有账单，期初不能直接修改；如需纠正余额，请使用余额调整"
            if (database.ledger().hasEntries(original.id)) {
                require(current.openingMinor == amount && current.openingAt == at) {
                    lockedOpening
                }
            }
            val updated = dao.updateAccount(original.id, original.version, Math.addExact(original.version, 1),
                name.trim(), type, amount, at, icon, sort)
            check(updated == 1) { "账户已更新，请重新打开后再保存" }
            original.id
        }
    }

    suspend fun setAccountArchived(value: Account, archived: Boolean) = database.withTransaction {
        check(dao.archiveAccount(value.id, value.version, Math.addExact(value.version, 1), archived) == 1) {
            "账户已更新，请重新打开"
        }
    }

    suspend fun categoryDirectionLockReason(categoryId: Long): String? = when {
        dao.hasChildCategories(categoryId) -> "已有二级分类，不能修改收支方向"
        dao.hasBudgetPlansForCategory(categoryId) -> "已被预算引用，不能修改收支方向"
        dao.hasTransactionReferencesForCategory(categoryId) -> "已被账单引用，不能修改收支方向"
        else -> null
    }

    suspend fun saveCategory(original: Category?, name: String, direction: String, parentId: Long?,
                             icon: String?, sort: Int): Long = database.withTransaction {
        require(name.isNotBlank()) { "请填写分类名称" }
        require(direction in listOf("EXPENSE", "INCOME")) { "分类方向无效" }
        if (parentId != null) {
            val parent = requireNotNull(dao.category(parentId)) { "上级分类不存在" }
            require(parent.parentId == null && parent.direction == direction && !parent.archived) { "请选择同方向的可用一级分类" }
            require(parentId != original?.id) { "分类不能作为自己的上级" }
        }
        if (original == null) {
            dao.insertCategory(Category(parentId = parentId, name = name.trim(), direction = direction, iconKey = icon, sortOrder = sort))
        } else {
            val current = requireNotNull(dao.category(original.id)) { "分类不存在" }
            if (current.direction != direction) {
                val lockReason = categoryDirectionLockReason(current.id)
                require(lockReason == null) { lockReason!! }
                database.memoryRules().deleteClassificationRulesForCategory(current.id)
                database.memoryRules().deleteCategoryAccountPreference(current.id)
            }
            if (parentId != null) {
                require(!dao.hasChildCategories(current.id)) { "分类下已有二级分类，不能设为下级分类" }
            }
            check(dao.updateCategory(current.id, name.trim(), direction, parentId, icon, sort) == 1) { "分类不存在" }
            if (current.direction != direction) {
                val oldPinnedKey = if (current.direction == "EXPENSE") "pinned_expense_categories" else "pinned_income_categories"
                val settings = JSONObject(dao.currentSettings() ?: "{}")
                val oldPinned = readPinnedCategoryIds(settings.toString(), oldPinnedKey).toMutableList()
                if (oldPinned.remove(current.id)) {
                    settings.put(oldPinnedKey, org.json.JSONArray(oldPinned))
                    dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
                }
            }
            current.id
        }
    }

    suspend fun findOrCreateSubcategory(
        name: String,
        direction: String,
        parentId: Long? = null,
        newParentName: String? = null,
        icon: String? = null,
    ): Pair<Long, Long> = database.withTransaction {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty() && trimmedName.length <= 20) { "请填写 1 到 20 字的二级分类名称" }
        require(direction in listOf("EXPENSE", "INCOME")) { "分类方向无效" }
        val trimmedParentName = newParentName?.trim()?.takeIf { it.isNotEmpty() }
        require((parentId != null) xor (trimmedParentName != null)) {
            "请选择已有上级分类，或填写新的一级分类名称"
        }
        val all = dao.allCategoriesList()
        val resolvedParent: Category = if (parentId != null) {
            val parent = requireNotNull(dao.category(parentId)) { "上级分类不存在" }
            require(parent.parentId == null && parent.direction == direction && !parent.archived) {
                "请选择同方向的可用一级分类"
            }
            parent
        } else {
            val parentName = requireNotNull(trimmedParentName)
            require(parentName.length <= 20) { "请填写 1 到 20 字的一级分类名称" }
            val normalizedParent = MemoryRuleMatcher.normalizeMerchantKey(parentName)
            val matches = all.filter {
                !it.archived && it.direction == direction && it.parentId == null &&
                    MemoryRuleMatcher.normalizeMerchantKey(it.name) == normalizedParent
            }
            require(matches.size <= 1) { "存在同名一级分类，请手动选择上级分类" }
            matches.singleOrNull() ?: run {
                val maxRootSort = all.filter { it.direction == direction && it.parentId == null }
                    .maxOfOrNull { it.sortOrder } ?: -1
                val root = Category(
                    parentId = null,
                    name = parentName,
                    direction = direction,
                    iconKey = icon?.takeIf { it.isNotBlank() } ?: "other",
                    sortOrder = maxRootSort + 1,
                )
                root.copy(id = dao.insertCategory(root))
            }
        }
        val normalizedChild = MemoryRuleMatcher.normalizeMerchantKey(trimmedName)
        require(normalizedChild != MemoryRuleMatcher.normalizeMerchantKey(resolvedParent.name)) {
            "二级分类名称不能与一级分类相同"
        }
        val matches = all.filter {
            !it.archived &&
                it.direction == direction &&
                it.parentId == resolvedParent.id &&
                MemoryRuleMatcher.normalizeMerchantKey(it.name) == normalizedChild
        }
        require(matches.size <= 1) { "存在同名二级分类，请手动选择分类" }
        matches.singleOrNull()?.let { return@withTransaction resolvedParent.id to it.id }
        val maxChildSort = all.filter { it.direction == direction && it.parentId == resolvedParent.id }
            .maxOfOrNull { it.sortOrder } ?: -1
        val effectiveIcon = icon?.takeIf { it.isNotBlank() } ?: resolvedParent.iconKey ?: "other"
        val childId = dao.insertCategory(
            Category(
                parentId = resolvedParent.id,
                name = trimmedName,
                direction = direction,
                iconKey = effectiveIcon,
                sortOrder = maxChildSort + 1,
            ),
        )
        resolvedParent.id to childId
    }

    suspend fun setCategoryArchived(value: Category, archived: Boolean) = database.withTransaction {
        check(dao.archiveCategory(value.id, archived) == 1) { "分类不存在" }
    }

    internal data class MergePlan(
        val source: Category, val target: Category, val bills: List<ReviewChange>,
        val rules: List<ClassificationRule>, val preference: CategoryAccountPreference?,
        val pinned: List<Long>, val pinKey: String,
    )

    internal suspend fun previewMerge(source: Category, target: Category): MergePlan = database.withTransaction {
        require(source.id != target.id && source.direction == target.direction && !source.archived && !target.archived)
        for (item in listOf(source, target)) {
            check(dao.category(item.id) == item && !dao.hasChildCategories(item.id) &&
                (item.parentId == null || dao.category(item.parentId)?.archived == false)) { "分类已变化，请重新检查" }
            check(!dao.hasBudgetPlansForCategory(item.id) &&
                (source.parentId == target.parentId || item.parentId == null || !dao.hasBudgetPlansForCategory(item.parentId))) {
                "合并会影响预算，请先调整关联预算"
            }
        }
        check(!dao.hasItemOrReceiptCategory(source.id)) { "关联了商品或到账分配，请先逐笔核对" }
        val memory = database.memoryRules()
        val preference = memory.findCategoryAccountPreference(source.id)
        check(preference == null || memory.findCategoryAccountPreference(target.id) == null) { "两个分类都有账户偏好，请先核对" }
        val pinKey = if (source.direction == "EXPENSE") "pinned_expense_categories" else "pinned_income_categories"
        val bills = database.ledger().exportTransactions(false).map { it.checked() }.filter { it.categoryId == source.id }
            .map { ReviewChange(it.id, it.version, target.id, it.note) }
        MergePlan(source, target, bills, memory.allClassificationRules().filter { it.categoryId == source.id },
            preference, readPinnedCategoryIds(dao.currentSettings(), pinKey), pinKey)
    }

    internal suspend fun mergeCategories(plan: MergePlan): suspend () -> Unit = database.withTransaction {
        val (source, target, bills, rules, preference, pinned, pinKey) = plan
        check(plan == previewMerge(source, target)) { "影响范围已变化，请重新检查" }
        val memory = database.memoryRules()
        val reverse = if (bills.isEmpty()) emptyList() else ledger.applyReview(bills)
        val moved = rules.map { it.copy(categoryId = target.id) }
        moved.forEach { check(memory.updateClassificationRule(it) == 1) }
        val transferred = preference?.copy(categoryId = target.id)
        if (transferred != null) {
            check(memory.deleteCategoryAccountPreference(source.id) == 1)
            memory.upsertCategoryAccountPreference(transferred)
        }
        suspend fun pins(ids: List<Long>) {
            val json = JSONObject(dao.currentSettings() ?: "{}").put(pinKey, org.json.JSONArray(ids))
            dao.saveSettings(AppSettings(settingsJson = json.toString(), updatedAt = System.currentTimeMillis()))
        }
        val newPins = pinned.map { if (it == source.id) target.id else it }.distinct()
        if (newPins != pinned) pins(newPins)
        setCategoryArchived(source, true)
        val undo: suspend () -> Unit = {
            database.withTransaction {
                check(dao.category(source.id) == source.copy(archived = true))
                setCategoryArchived(source, false)
                val current = previewMerge(source, target)
                check(current.bills.isEmpty() && current.rules.isEmpty() && current.preference == null)
                if (reverse.isNotEmpty()) ledger.applyReview(reverse)
                moved.forEach { check(memory.classificationRule(it.id) == it) }
                rules.forEach { check(memory.updateClassificationRule(it) == 1) }
                if (preference != null) {
                    check(memory.findCategoryAccountPreference(target.id) == transferred)
                    check(memory.deleteCategoryAccountPreference(target.id) == 1)
                    memory.upsertCategoryAccountPreference(preference)
                }
                if (newPins != pinned) {
                    check(current.pinned == newPins)
                    pins(pinned)
                }
            }
        }
        undo
    }

    companion object {
        val accountTypes = listOf("CASH", "BANK", "WALLET", "PLATFORM", "OTHER")
        val homeBillCounts = listOf(3, 5, 8, 10)
        private const val PINNED_HOME_BUDGET_KEY = "pinned_home_budget_id"
        private const val SHOW_HOME_BUDGET_KEY = "show_home_budget"
        private const val WECHAT_AUTO_RECORD_KEY = "auto_record_wechat_enabled"
        private const val AUTO_RECORD_MASTER_ENABLED_KEY = "auto_record_master_enabled"
        private const val WECHAT_HISTORY_DETAIL_KEY = "auto_record_wechat_history_detail_enabled"
        private const val AUTOMATION_ALERT_MODE_KEY = "auto_record_alert_mode"
        private const val AUTO_MEMORY_ENABLED_KEY = "auto_record_memory_enabled"
        private const val BUILTIN_CATEGORY_LEXICON_ENABLED_KEY = "builtin_category_lexicon_enabled"
        private const val AUTO_CHANNEL_TAG_ENABLED_KEY = "auto_record_channel_tag_enabled"

        internal fun isAutomationMemoryEnabled(json: String?): Boolean =
            JSONObject(json ?: "{}").optBoolean(AUTO_MEMORY_ENABLED_KEY, true)

        internal fun isBuiltinCategoryLexiconEnabled(json: String?): Boolean =
            JSONObject(json ?: "{}").optBoolean(BUILTIN_CATEGORY_LEXICON_ENABLED_KEY, true)

        private fun readAutomationAlertMode(json: String?): AutomationAlertMode = runCatching {
            val raw = JSONObject(json ?: "{}").opt(AUTOMATION_ALERT_MODE_KEY) as? String
            AutomationAlertMode.fromStorage(raw)
        }.getOrDefault(AutomationAlertMode.OVERLAY)

        private fun readAutomationMasterEnabled(json: String?): Boolean = runCatching {
            val obj = JSONObject(json ?: "{}")
            if (obj.has(AUTO_RECORD_MASTER_ENABLED_KEY)) {
                obj.optBoolean(AUTO_RECORD_MASTER_ENABLED_KEY, false)
            } else {
                AutomationPlatform.entries.any { obj.optBoolean(it.settingsKey, false) }
            }
        }.getOrDefault(false)

        private fun readSelectedPlatforms(json: String?): Set<AutomationPlatform> = runCatching {
            val obj = JSONObject(json ?: "{}")
            AutomationPlatform.entries.filterTo(LinkedHashSet()) { platform ->
                obj.optBoolean(platform.settingsKey, false)
            }
        }.getOrDefault(emptySet())

        private fun readEnabledPlatforms(json: String?): Set<AutomationPlatform> =
            if (readAutomationMasterEnabled(json)) readSelectedPlatforms(json) else emptySet()

        private fun readPinnedHomeBudgetId(json: String?): Long? = runCatching {
            val raw: Any? = JSONObject(json ?: "{}").opt(PINNED_HOME_BUDGET_KEY)
            if (raw is Number) raw.toLong().takeIf { it > 0L }
            else if (raw is String) raw.toLongOrNull()?.takeIf { it > 0L }
            else null
        }.getOrNull()

        private fun readShowHomeBudget(json: String?): Boolean = runCatching {
            (JSONObject(json ?: "{}").opt(SHOW_HOME_BUDGET_KEY) as? Boolean) ?: true
        }.getOrDefault(true)

        internal suspend fun clearPinnedHomeBudgetInTransaction(dao: FoundationDao, planId: Long) {
            val settings = JSONObject(dao.currentSettings() ?: "{}")
            if (readPinnedHomeBudgetId(settings.toString()) == planId) {
                settings.remove(PINNED_HOME_BUDGET_KEY)
                dao.saveSettings(AppSettings(settingsJson = settings.toString(), updatedAt = System.currentTimeMillis()))
            }
        }

        private fun readPinnedCategoryIds(json: String?, key: String): List<Long> = runCatching {
            val array = JSONObject(json ?: "{}").optJSONArray(key) ?: return emptyList()
            buildList {
                for (index in 0 until array.length()) {
                    array.optLong(index, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }
}
