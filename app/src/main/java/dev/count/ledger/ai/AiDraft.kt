package dev.count.ledger.ai

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationNoteSynthesizer
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.WeChatAccountMatcher
import dev.count.ledger.automation.WeChatParsedDraft
import dev.count.ledger.data.Account
import dev.count.ledger.data.Category
import dev.count.ledger.data.MemoryRuleMatcher
import org.json.JSONArray
import org.json.JSONObject

private val sensitive = Regex("""(?i)验证码|密码|口令|交易单号|订单号|地址|手机号|联系电话|收货人|收件人|提取码|取件码|校验码|银行卡号|\d+号楼|https?://|@|(?:\d[ -]?){5,}|sk-""")

internal fun safeLabel(raw: String?): String? = raw?.trim()?.takeIf {
    it.length in 1..80 && !sensitive.containsMatchIn(it) && it.none(Char::isISOControl)
}

// Passed directly from this observation to its request. Card suffixes never enter draft JSON.
internal class TransferEvidence(val taskId: String, val version: Long, parsed: WeChatParsedDraft) {
    val source = safeLabel(parsed.paymentChannelHint)
    val destination = safeLabel(parsed.transferToAccountHint)
    val sourceTail = parsed.ephemeralCardTail4?.takeIf { it.matches(Regex("[0-9]{4}")) }
    val destinationTail = parsed.ephemeralTransferToCardTail4?.takeIf { it.matches(Regex("[0-9]{4}")) }
    val amount = parsed.amountMinor
    val complete = parsed.confirmedInternalTransfer
}

internal class AiDraft private constructor(
    val body: JSONObject,
    private val categories: List<Long>,
    private val accounts: List<Long>,
    private val products: List<String>,
    private val merchant: String?,
    private val wantNote: Boolean,
    val transfer: TransferEvidence? = null,
    private val sources: Map<String, Long> = emptyMap(),
    private val destinations: Map<String, Long> = emptyMap(),
) {
    fun sameCandidates(other: AiDraft) = categories == other.categories && accounts == other.accounts &&
        sources == other.sources && destinations == other.destinations &&
        body.toString() == other.body.toString()

    private fun strictPositiveIndex(raw: String): String? {
        val parsed = raw.toIntOrNull() ?: return null
        return raw.takeIf { parsed > 0 && raw == parsed.toString() }
    }

    fun applyTo(payload: AutomationDraftPayload, response: String): AutomationDraftPayload? {
        val trimmed = response.trim()
        val json = if (trimmed.startsWith("```") && trimmed.endsWith("```") && trimmed.length >= 6) {
            trimmed.drop(3).dropLast(3).trim().let { if (it.startsWith("json", true)) it.drop(4).trim() else it }
        } else {
            trimmed
        }
        val values = mutableMapOf<String, String?>()
        try {
            JsonReader(StringReader(json)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name in values) return null
                    if (transfer != null) {
                        if (name !in setOf("from", "to") || !body.has(name)) return null
                    } else if (name !in setOf("category", "account", "note")) return null
                    values[name] = when (reader.peek()) {
                        JsonToken.NULL -> { reader.nextNull(); null }
                        JsonToken.NUMBER -> if (name != "note") strictPositiveIndex(reader.nextString()) ?: return null else return null
                        JsonToken.STRING -> if (name == "note") reader.nextString() else strictPositiveIndex(reader.nextString()) ?: return null
                        else -> return null
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
            }
        } catch (_: Exception) {
            return null
        }
        if (transfer != null) {
            val from = values["from"]?.let { sources[it] ?: return null }
            val to = values["to"]?.let { destinations[it] ?: return null }
            if (from == null && to == null) return null
            val source = payload.accountId ?: from
            val destination = payload.toAccountId ?: to
            if (source == destination) return null
            return payload.copy(accountId = source, toAccountId = destination,
                aiAccount = payload.aiAccount || from != null, aiToAccount = payload.aiToAccount || to != null,
                confirmedInternalTransfer = transfer.complete && source != null && destination != null &&
                    !payload.aiAccount && !payload.aiToAccount &&
                    (from == null || sources.size == 1) && (to == null || destinations.size == 1))
        }
        val categoryRaw = values["category"]
        val category = if (categories.isEmpty()) null else categoryRaw?.let {
            it.toIntOrNull()?.let { index -> categories.getOrNull(index - 1) } ?: return null
        }
        val accountRaw = values["account"]
        val account = if (accounts.isEmpty()) null else accountRaw?.let {
            it.toIntOrNull()?.let { index -> accounts.getOrNull(index - 1) } ?: return null
        }
        val note = safeLabel(values["note"])?.takeIf { text ->
            wantNote && text.length <= 48 && text.split('、', '·', '，', ',').all { part ->
                part.trim().length >= 2 && products.any { it.contains(part.trim(), ignoreCase = true) }
            }
        }
        if (category == null && account == null && note == null) return null
        return payload.copy(
            categoryId = category ?: payload.categoryId,
            accountId = account ?: payload.accountId,
            aiCategory = category != null || payload.aiCategory,
            aiAccount = account != null || payload.aiAccount,
            note = note?.let { if (merchant == null || it.contains(merchant)) it else "$merchant · $it" } ?: payload.note,
            noteAutoGenerated = note != null || payload.noteAutoGenerated,
        ).takeUnless { it == payload }
    }

    companion object {
        fun prepare(
            config: AiConfig,
            platform: AutomationPlatform,
            payload: AutomationDraftPayload,
            categories: List<Category>,
            accounts: List<Account>,
            transfer: TransferEvidence? = null,
        ): AiDraft? {
            if (payload.amountStatus != AmountExtractionStatus.EXACT || (payload.amountMinor ?: 0) <= 0 ||
                !payload.advisoryNotice.isNullOrBlank() || payload.editedFields.isNotEmpty()
            ) return null
            if (payload.transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER) {
                if (!config.accounts || transfer == null || transfer.amount != payload.amountMinor ||
                    payload.accountId != null && payload.toAccountId != null) return null
                val body = JSONObject().put("platform", platform.shortName).put("type", "TRANSFER")
                val candidates = accounts.filter { !it.archived && it.nature == "ASSET" &&
                    it.id != payload.accountId && it.id != payload.toAccountId && safeLabel(it.name) != null }
                fun side(key: String, selected: Long?, hint: String?, tail: String?): Map<String, Long> {
                    if (selected != null || hint == null) return emptyMap()
                    val labels = JSONObject()
                    val ids = linkedMapOf<String, Long>()
                    candidates.forEachIndexed { i, account ->
                        if (!WeChatAccountMatcher.compatibleTransferCandidate(hint, tail, account, platform)) return@forEachIndexed
                        val index = (i + 1).toString()
                        ids[index] = account.id
                        labels.put(index, account.name)
                    }
                    if (ids.isEmpty() || ids.size > 24) return emptyMap()
                    body.put(key, JSONObject().put("hint", hint).put("tail4", tail).put("candidates", labels))
                    return ids
                }
                val from = side("from", payload.accountId, transfer.source, transfer.sourceTail)
                val to = side("to", payload.toAccountId, transfer.destination, transfer.destinationTail)
                if (from.isEmpty() && to.isEmpty()) return null
                return AiDraft(body, emptyList(), emptyList(), emptyList(), null, false, transfer, from, to)
            }
            if (payload.transactionType !in setOf("EXPENSE", "INCOME")) return null
            val merchant = safeLabel(AutomationNoteSynthesizer.cleanSpecificMerchant(payload.merchant))
            val products = AutomationNoteSynthesizer.cleanItemList(payload.items.map { it.name }, merchant)
                .mapNotNull(::safeLabel).take(8)
            if (merchant == null && products.isEmpty()) return null
            val body = JSONObject().put("platform", platform.shortName).put("type", payload.transactionType)
                .put("merchant", merchant).put("products", JSONArray(products))
            val categoryIds = mutableListOf<Long>()
            val accountIds = mutableListOf<Long>()
            if (config.categories && payload.categoryId == null) {
                val selectable = MemoryRuleMatcher.buildSelectableCategoryIds(categories, payload.transactionType)
                val parents = categories.associateBy { it.id }
                val labels = JSONObject()
                for (category in categories) {
                    if (category.id !in selectable || categoryIds.size >= 120) continue
                    val name = safeLabel(category.name) ?: continue
                    val parent = safeLabel(parents[category.parentId]?.name)
                    categoryIds.add(category.id)
                    labels.put(categoryIds.size.toString(), if (parent == null) name else "$parent / $name")
                }
                if (categoryIds.isNotEmpty()) body.put("category", labels)
            }
            val hint = safeLabel(payload.paymentChannelHint)
            if (config.accounts && payload.accountId == null && hint != null) {
                val labels = JSONObject()
                for (account in accounts) {
                    if (account.archived || account.nature != "ASSET" || accountIds.size >= 24) continue
                    val name = safeLabel(account.name) ?: continue
                    accountIds.add(account.id)
                    labels.put(accountIds.size.toString(), name)
                }
                if (accountIds.isNotEmpty()) body.put("account", labels).put("payment", hint)
            }
            val wantNote = config.notes && products.size >= 2 && (payload.noteAutoGenerated || payload.note.isNullOrBlank())
            if (categoryIds.isEmpty() && accountIds.isEmpty() && (!wantNote || config.economy)) return null
            if (wantNote) body.put("note", "从商品原文选最多三个短名称，用顿号分隔")
            return AiDraft(body, categoryIds, accountIds, products, merchant, wantNote)
        }
    }
}
