package dev.count.ledger.ui

import dev.count.ledger.ai.AiFailure
import dev.count.ledger.core.Money
import dev.count.ledger.data.*
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal data class LocalBill(
    val entry: LedgerEntrySummary,
    val direction: String,
    val categoryName: String?,
    val amountMinor: Long,
    val settlementStatus: String? = null,
    val categoryId: Long? = entry.transaction.categoryId,
) {
    val tx get() = entry.transaction
    val date get() = statisticsDateOf(tx)
    val pending get() = settlementStatus == "PENDING"
    val label get() = if (pending) "待结算" else if (direction == "INCOME") "收入" else "已确定支出"
}

internal fun MonthStatisticDetails.localBills() = expenseEntries.map { entry ->
    val projection = expenseProjections.getValue(entry.transaction.id)
    LocalBill(entry, "EXPENSE", entry.categoryName, projection.finalPersonalMinor ?: projection.temporaryNetMinor,
        projection.budgetStatus)
} + incomeEntries.map { LocalBill(it.summary, "INCOME", it.categoryName, it.contributionMinor, categoryId = it.categoryId) }

internal data class LocalMatch(
    val id: Long,
    val title: String,
    val detail: String,
    val change: ReviewChange? = null,
    val expectedCategory: String? = null,
)

internal data class LocalAnswer(val summary: String, val matches: List<LocalMatch>, val editing: Boolean = false)

// Restrict selection to a recognized date and a literal filter. Never drop unparsed conditions on writes.
private val datePrefix = Regex("""^(\d{4}-\d{2}-\d{2}(?:至\d{4}-\d{2}-\d{2})?|\d{4}-\d{2}|\d{4}年(?:\d{1,2}月)?|今年|去年|全年|本月|这个月|上月|上个月|今天|昨天|本范围)""")
private val batchCommand = Regex("""^(?:请)?(?:将|把)?(.+?)(分类|备注)(?:改成|改为|设为|换成)(.+)$""")
private val writeIntent = Regex("改为|改成|修改|换成|设为|删除|清空|清除|恢复备份|调整|更改|批量改|转移|改到|改下|改一下")
private val questionEnd = Regex("""(?:一共|总共|总计|共计|合计)?(?:花了?多少(?:钱)?|花费(?:了)?多少(?:钱)?|多少钱|用了多少|还有多少|多少笔|有哪些|(?:金额|总额)?是多少|多少|明细|账单|金额|情况)[？?。]?$""")
private val medicines = listOf("药店", "药房", "药品", "药费", "买药", "购药", "制药", "布洛芬", "阿莫西林")

private fun dates(base: AiStatsScope, prefix: String, today: LocalDate): Pair<LocalDate, LocalDate> {
    fun month(m: YearMonth) = m.atDay(1) to m.atEndOfMonth()
    fun year(y: Int) = LocalDate.of(y, 1, 1) to LocalDate.of(y, 12, 31)
    return when (prefix) {
        "", "本范围" -> LocalDate.parse(base.start) to LocalDate.parse(base.end)
        "今天" -> today to today
        "昨天" -> today.minusDays(1).let { it to it }
        "今年" -> year(today.year)
        "去年" -> year(today.year - 1)
        "全年" -> year(LocalDate.parse(base.start).year)
        "本月", "这个月" -> month(YearMonth.from(today))
        "上月", "上个月" -> month(YearMonth.from(today).minusMonths(1))
        else -> when {
            prefix.endsWith("年") -> year(prefix.take(4).toInt())
            prefix.endsWith("月") -> month(YearMonth.of(prefix.take(4).toInt(), prefix.substring(5).dropLast(1).toInt()))
            prefix.length == 7 -> month(YearMonth.parse(prefix))
            else -> LocalDate.parse(prefix.take(10)) to LocalDate.parse(prefix.takeLast(10))
        }
    }
}

internal suspend fun localLedgerAnswer(
    repo: FoundationRepository, scope: AiStatsScope, prompt: String, today: LocalDate = LocalDate.now(),
): LocalAnswer? = withContext(Dispatchers.Default) {
    if (prompt.startsWith("请生成本范围的") && !writeIntent.containsMatchIn(prompt)) return@withContext null
    val command = batchCommand.matchEntire(prompt)
    if (command == null && writeIntent.containsMatchIn(prompt))
        throw AiFailure("仅支持明确筛选后修改分类或备注。账户、金额和资金关联请打开账单逐笔核对。")
    val field = command?.groupValues?.get(2)
    val value = command?.groupValues?.get(3)?.trim()
    if (value != null && value.length !in 1..120) throw AiFailure("请填写 1–120 个字")
    val input = (command?.groupValues?.get(1) ?: prompt).trim()
        .replaceFirst(Regex("^(?:请)?(?:帮我)?(?:查看|查询|查一下|查查|查|列出|统计一下|统计|看看|算算)"), "")
    val prefix = datePrefix.find(input)?.value.orEmpty()
    val raw = input.removePrefix(prefix).trim().removePrefix("的")
    val filter = (if (command == null) raw.replace(questionEnd, "").trimEnd('？','?','。') else raw).trim()
    val kind = listOf("商户", "商品", "分类").firstOrNull { filter.startsWith(it) }
    val literal = if (kind == null) filter.removeSuffix("的") else filter
    val subject = when (literal) {
        "在美团外卖", "在美团外卖上", "美团外卖上", "美团外卖消费" -> "美团外卖"
        "买药费", "买药支出", "买药消费" -> "买药"
        else -> literal
    }
    val name = kind?.let { subject.removePrefix(it).trim() }
    val named = subject in setOf("美团外卖", "买药", "药费", "支出", "消费", "收入", "待结算", "待回款", "预算",
        "固定开销", "异常消费", "收支", "全部账单", "全部", "未分类")
    if (!named && kind == null && !(subject.isBlank() && prefix.isNotEmpty() && command == null)) {
        if (command != null || input != prompt || prefix.isNotEmpty() && questionEnd.containsMatchIn(raw))
            throw AiFailure("请明确条件，如「今年商户星巴克」「商品豆浆」「本月分类早餐」。暂不支持组合筛选。")
        return@withContext null
    }
    if (name != null && name.isBlank()) throw AiFailure("请填写$kind 名称")
    val (start, end) = try { dates(scope, prefix, today) }
        catch (_: Exception) { throw AiFailure("日期无效，请检查年月日") }
    val years = StatisticsPeriod.MIN_STATISTICS_YEAR..StatisticsPeriod.MAX_STATISTICS_YEAR
    if (start > end || start.year !in years || end.year !in years) throw AiFailure("日期超出统计范围")
    fun heading(categories: Map<Long, Category>) = listOfNotNull("$start 至 $end", scope.direction?.let { typeName(it) },
        scope.categoryId?.let { (categories[it]?.name ?: "未分类") + if (scope.categoryExact) "（仅本级）" else "" },
        subject.ifBlank { "收支" }).joinToString(" · ")
    if (subject == "预算") {
        if (command != null || scope.direction == "INCOME") throw AiFailure("请在支出范围查看预算")
        val categories = repo.categories.first().associateBy { it.id }
        val plans = repo.budget.progressForRange(start, end.plusDays(1), includeEvidence = true).first().filter {
            scope.categoryId == null || it.plan.categoryId == scope.categoryId &&
                (!scope.categoryExact || categories.values.none { c -> c.parentId == scope.categoryId })
        }
        val lines = plans.joinToString("\n") {
            "${it.plan.name}（${it.period.startDate} 至 ${LocalDate.parse(it.period.endDate).minusDays(1)}）" +
                "周期限额 ¥${Money.format(it.period.limitMinor)}，范围内已用 ¥${Money.format(it.confirmed)}，" +
                "待结算 ¥${Money.format(it.pending)}，异常 ${it.conflictCount} 笔"
        }
        // A bill can belong to a total plan and a category plan. Show one link and name both.
        val byBill = plans.flatMap { plan -> plan.evidence.map { (id, projection) ->
            id to (plan.plan.name to projection)
        } }.groupBy({ it.first }, { it.second })
        val links = byBill.map { (id, sources) ->
            val projection = sources.first().second
            val amount = when (projection.budgetStatus) {
                "PENDING" -> "待结算净额 ¥" + Money.format(projection.temporaryNetMinor)
                "FINAL" -> "已用 ¥" + Money.format(requireNotNull(projection.finalPersonalMinor))
                else -> "结算异常，未计入"
            }
            LocalMatch(id, "${projection.expenseDate} · $amount", sources.joinToString("、") { it.first })
        }.sortedByDescending { it.title }
        return@withContext LocalAnswer(heading(categories) + "\n" + lines.ifBlank { "没有匹配的预算" }, links)
    }
    val stats = repo.statistics.rangeDetails(start, end.plusDays(1), scope.direction, scope.categoryId,
        scope.categoryExact).first().total
    val categories = stats.categories.associateBy { it.id }
    val bills = stats.localBills()
    val receivables = if (subject == "待回款")
        repo.ledger.pendingExpenses.first().associateBy { it.transaction.id } else emptyMap()
    var unknown = 0
    val needsTerms = kind == "商品" || subject in setOf("美团外卖", "买药", "药费")
    val (products, tags) = if (needsTerms) repo.ledger.searchTerms(bills.map { it.tx.id })
        else emptyMap<Long, List<String>>() to emptyMap<Long, List<String>>()
    val term = name?.let {
        val names = when (kind) {
            "商户" -> bills.mapNotNull { bill -> bill.tx.merchant }
            "商品" -> products.values.flatten()
            else -> categories.values.map { category -> category.name }
        }
        resolveLedgerTerm(it, names, command != null)
    }
    val signals = if (subject == "固定开销" || subject == "异常消费") spendingSignals(bills) else emptyMap()
    val allowed = if (field == "分类") listOf("EXPENSE", "INCOME").associateWith { direction ->
        val ids = MemoryRuleMatcher.buildSelectableCategoryIds(stats.categories, direction)
        stats.categories.singleOrNull { it.id in ids && it.name == value }
    } else emptyMap()
    val sums = linkedMapOf<String, Long>()
    val counts = mutableMapOf<String, Int>()
    val matches = bills.sortedWith(compareByDescending<LocalBill> { it.tx.occurredAt }.thenByDescending { it.tx.id })
        .mapNotNull { bill ->
            val tx = bill.tx
            val path = listOfNotNull(categories[bill.categoryId]?.parentId?.let { categories[it]?.name }, bill.categoryName)
            val items = products[tx.id].orEmpty()
            val remaining = if (subject == "待回款") {
                if (!bill.pending) return@mapNotNull null
                val row = receivables[tx.id] ?: throw AiFailure("结算状态已变化，请重新查询")
                buildList<Pair<String, Long?>> {
                    if (row.aaStatus == "OPEN") add("AA" to row.aaRemaining)
                    if (row.reimbursementStatus == "OPEN") add("报销" to row.reimbursementRemaining)
                }.filter { (_, amount) -> amount == null || amount > 0 }
            } else emptyList()
            val evidence = when (kind) {
                "商户" -> tx.merchant?.takeIf { it.contains(term!!, true) }
                "商品" -> items.find { it.contains(term!!, true) }
                "分类" -> path.find { it == term }
                else -> when (subject) {
                    "待回款" -> remaining.takeIf { it.isNotEmpty() }?.joinToString(" · ") { (type, amount) ->
                        type + (amount?.let { "预计还差 ¥" + Money.format(it) } ?: "金额未确定")
                    }
                    "待结算" -> if (bill.pending) "净额不代表应收款" else null
                    "收入" -> if (bill.direction == "INCOME") "" else null
                    "支出", "消费" -> if (bill.direction == "EXPENSE") "" else null
                    "未分类" -> if (bill.categoryId == null) "" else null
                    "固定开销", "异常消费" -> signals[tx.id]?.find { it.startsWith(subject) }
                    "美团外卖", "买药", "药费" -> {
                        val words = listOfNotNull(tx.merchant, tx.note) + items + tags[tx.id].orEmpty() + path
                        when {
                            bill.direction != "EXPENSE" -> null
                            subject != "美团外卖" -> words.find { word -> medicines.any { it in word } }
                            words.none { "美团" in it } -> null
                            else -> words.find { "外卖" in it || "餐饮" in it || "外送" in it }
                        }
                    }
                    else -> ""
                }
            } ?: return@mapNotNull null
            val label = if (remaining.isEmpty()) bill.label else "预计待回款（已知部分）"
            val amount = if (remaining.isEmpty()) bill.amountMinor else {
                if (remaining.any { it.second == null }) unknown++
                remaining.mapNotNull { it.second }.takeIf { it.isNotEmpty() }?.fold(0L, Money::add)
            }
            if (amount != null) {
                sums[label] = Money.add(sums[label] ?: 0L, amount)
                counts[label] = (counts[label] ?: 0) + 1
            }
            val title = "${bill.date} · ${tx.merchant ?: bill.categoryName ?: label}" +
                (amount?.let { " · ¥" + Money.format(it) } ?: "")
            val detail = listOf(label, path.joinToString(" / "), evidence).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            if (field == null) return@mapNotNull LocalMatch(tx.id, title, detail)
            val category = allowed[tx.type]
            val old = if (field == "备注") tx.note else bill.categoryName
            val exclusion = when {
                tx.type !in setOf("EXPENSE","INCOME") || tx.source !in editableSources -> "非普通收支"
                field == "分类" && category == null -> "无唯一可用的同方向分类"
                old == value -> "已是指定内容"
                else -> null
            }
            if (exclusion != null) return@mapNotNull LocalMatch(tx.id, title, "$detail\n排除 · $exclusion")
            LocalMatch(tx.id, title, "$detail\n$field · ${old ?: "未填写"} → $value",
                ReviewChange(tx.id, tx.version, category?.id ?: tx.categoryId, if (field == "备注") value else tx.note),
                category?.name)
        }
    val summary = buildList {
        add(heading(categories))
        if (kind == "商户" || kind == "商品") add("按名称包含「$term」匹配")
        if (subject == "美团外卖") add("按美团与外卖、外送或餐饮线索匹配，请核对明细")
        if (subject == "买药" || subject == "药费") add("按药店、药品等关键词匹配，可能有遗漏或非药品")
        sums.forEach { (label, sum) -> add("$label${if (label == "待结算") "净额" else ""} ¥${Money.format(sum)}（${counts[label]} 笔）") }
        if (unknown > 0) add("$unknown 笔含未确定的待回款金额，未知部分未计入")
        if (matches.isEmpty()) add("没有匹配的统计明细")
        if (stats.conflictCount > 0) add("此日期与入口范围另有 ${stats.conflictCount} 笔结算异常，未计入")
        if (command != null) add("统计范围内匹配 ${matches.size} 笔，排除 ${matches.count { it.change == null }} 笔")
    }
    LocalAnswer(summary.joinToString("\n"), matches, command != null)
}

// Prefer the literal name. A grammatical 的 must never expand a write to an arbitrary substring.
private fun resolveLedgerTerm(raw: String, names: List<String>, editing: Boolean): String {
    val quoted = Regex("""^(?:为)?(?:「(.+)」|“(.+)”)(?:的)?$""").matchEntire(raw)
    if (quoted != null) return quoted.groupValues.drop(1).first { it.isNotEmpty() }.trim()
        .ifBlank { throw AiFailure("请填写名称") }
    if (names.any { it.contains(raw, true) }) return raw
    val candidates = listOf(raw.removeSuffix("的"), raw.removePrefix("为"), raw.removePrefix("为").removeSuffix("的"))
        .map { it.trim() }.distinct().filter { it.isNotBlank() && it != raw }
    val possible = candidates.filter { candidate -> names.any { it.contains(candidate, true) } }
    if (possible.isEmpty()) return raw
    val term = possible.singleOrNull()
    if (term == null || editing && names.any { it.contains(term, true) && !it.equals(term, true) })
        throw AiFailure("名称有歧义，请用「」标明完整筛选词，如商户「美的」")
    return term
}
