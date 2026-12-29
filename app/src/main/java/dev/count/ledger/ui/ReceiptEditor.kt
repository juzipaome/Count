package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.core.Money
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.ReceiptDraft
import dev.count.ledger.data.ReceiptPart
import dev.count.ledger.data.suggested
import dev.count.ledger.data.suggestEnd
import dev.count.ledger.data.checkedTotal
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.RecognitionTask
import dev.count.ledger.data.TransactionDetail
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ReceiptEditor(
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    expense: TransactionDetail?,
    editing: TransactionDetail?,
    done: () -> Unit,
    settlementOnly: Boolean = false,
    initialReceiptType: String? = null,
) {
    ReceiptFormSection(state, model, busy, expense, editing, done, settlementOnly, initialReceiptType = initialReceiptType)
}

@Composable
internal fun ReceiptFormSection(
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    expense: TransactionDetail?,
    editing: TransactionDetail?,
    done: () -> Unit,
    settlementOnly: Boolean = false,
    initialReceiptType: String? = null,
    initialParts: List<ReceiptPart> = emptyList(),
    sharedAmount: TextFieldState? = null,
    sharedAccount: MutableState<String>? = null,
    sharedTime: MutableState<String>? = null,
    sharedNote: TextFieldState? = null,
    allowTypeConversion: Boolean = false,
    onBlockedTypeChange: (() -> Unit)? = null,
    header: @Composable () -> Unit = {},
    automationDraft: RecognitionTask? = null,
    initialDraftPayload: AutomationDraftPayload? = null,
    initialDraftTime: String? = null,
    registerDraftReader: (() -> AutomationDraftPayload) -> Unit = {},
    draftBanner: @Composable (String?) -> Unit = {},
    sharedReceiptType: MutableState<String>? = null,
    sharedTargetId: MutableState<String>? = null,
    sharedParts: MutableState<List<ReceiptPart>>? = null,
    sharedPartInput: TextFieldState? = null,
    sharedAaEndChoices: MutableState<Map<Long, Boolean>>? = null,
    sharedAllocated: TextFieldState? = null,
    sharedEndSettlement: MutableState<Boolean?>? = null,
    sharedGeneratedNote: MutableState<String?>? = null,
    sharedTags: MutableState<List<String>>? = null,
    sharedOptions: MutableState<List<ReceiptExpenseOption>?>? = null,
    sharedOptionsError: MutableState<String?>? = null,
    onManageAllocations: ((Long) -> Unit)? = null,
) {
    val isAutomationDraft = automationDraft != null
    val original = editing?.transaction
    val originalId = original?.id
    val expenseId = expense?.transaction?.id
    val draftId = automationDraft?.id
    val linkedExpenseId = editing?.links?.singleOrNull()?.expenseId ?: expenseId
    val multipleAllocations = (editing?.links?.size ?: 0) > 1
    val hasCandidates = editing?.links?.any { it.linkState != "ACTIVE" || it.expenseDeleted } == true
    val keepAllocations = multipleAllocations || hasCandidates
    val originalTime = original?.let {
        Instant.ofEpochMilli(it.occurredAt)
            .atOffset(ZoneOffset.ofTotalSeconds(it.utcOffsetMin * 60))
            .toLocalDateTime()
            .format(transactionTimeFormatter)
    }
    val operationKey = rememberSaveable(originalId, expenseId, draftId) {
        original?.operationKey
            ?: initialDraftPayload?.operationKey?.takeIf { it.isNotBlank() }
            ?: automationDraft?.let {
                val prefix = AutomationPlatform.fromPackage(it.sourcePackage)?.defaultOperationKeyPrefix() ?: "auto-wechat-"
                "$prefix${it.id}"
            }
            ?: UUID.randomUUID().toString()
    }
    val openSettlementReceiptTypes = remember(expense, settlementOnly) {
        if (expense == null || !settlementOnly) emptyList()
        else listOfNotNull(
            ("REIMBURSEMENT" to "报销到账").takeIf {
                expense.settlementCases.any { it.value.kind == "REIMBURSEMENT" && it.value.status == "OPEN" }
            },
            ("AA_RECEIPT" to "AA 回款").takeIf {
                expense.settlementCases.any { it.value.kind == "AA" && it.value.status == "OPEN" }
            },
        )
    }
    val localReceiptType = rememberSaveable(originalId, expenseId, draftId, settlementOnly) {
        mutableStateOf(
            if (isAutomationDraft) {
                initialDraftPayload?.transactionType?.takeIf { it in dev.count.ledger.data.receiptTypes } ?: "REFUND"
            } else {
                original?.type?.takeIf { it in dev.count.ledger.data.receiptTypes } ?: initialReceiptType
                    ?: if (settlementOnly) openSettlementReceiptTypes.firstOrNull()?.first ?: "REIMBURSEMENT" else "REFUND"
            },
        )
    }
    var type by (sharedReceiptType ?: localReceiptType)
    LaunchedEffect(settlementOnly, openSettlementReceiptTypes, isAutomationDraft) {
        if (!isAutomationDraft && original == null && settlementOnly && openSettlementReceiptTypes.isNotEmpty() &&
            openSettlementReceiptTypes.none { it.first == type }
        ) {
            type = openSettlementReceiptTypes.first().first
        }
    }
    val receiptAccount = rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(editing?.entries?.singleOrNull()?.accountId?.toString() ?: "")
    }
    var accountId by (sharedAccount ?: receiptAccount)
    val amountState = sharedAmount ?: rememberSaveable(originalId, expenseId, draftId, saver = TextFieldState.Saver) {
        val suggestedTotal = if (initialParts.isEmpty()) null else
            runCatching { initialParts.checkedTotal(Long.MAX_VALUE) }.getOrNull()
        TextFieldState((original?.settlementMinor ?: suggestedTotal)?.let(Money::format).orEmpty())
    }
    val amount = amountState.text.toString()
    val localTargetId = rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(
            initialDraftPayload?.receiptExpenseId?.toString()
                ?: if (keepAllocations) "none" else linkedExpenseId?.toString() ?: "none",
        )
    }
    var targetId by (sharedTargetId ?: localTargetId)
    val allocatedField = sharedAllocated ?: rememberDraftText(originalId, expenseId, draftId) {
        initialDraftPayload?.receiptAllocatedMinor?.let(Money::format)
            ?: if (keepAllocations) "" else editing?.links?.singleOrNull()?.let {
                Money.format(it.amountMinor)
            } ?: ""
    }
    var allocated by allocatedField
    var wasKeepingAllocations by remember(originalId, expenseId, draftId) { mutableStateOf(keepAllocations) }
    var optionsReloadToken by remember(originalId, expenseId, draftId) { mutableIntStateOf(0) }
    LaunchedEffect(originalId, keepAllocations, editing?.transaction?.version) {
        if (wasKeepingAllocations && !keepAllocations) {
            val single = editing?.links?.singleOrNull()
            targetId = single?.expenseId?.toString() ?: "none"
            allocated = single?.let { Money.format(it.amountMinor) }.orEmpty()
            optionsReloadToken++
        }
        wasKeepingAllocations = keepAllocations
    }
    val localParts = rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(initialDraftPayload?.receiptParts ?: initialParts)
    }
    var parts by (sharedParts ?: localParts)
    val localAaEndChoices = rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(initialDraftPayload?.explicitAaEndChoices.orEmpty())
    }
    var aaEndChoices by (sharedAaEndChoices ?: localAaEndChoices)
    val noteField = sharedNote ?: rememberDraftText(originalId, expenseId, draftId) {
        original?.note ?: initialDraftPayload?.note ?: ""
    }
    var note by noteField
    val generatedNote = sharedGeneratedNote ?: rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf<String?>(null)
    }
    val noteAutoGenerated by rememberNoteOrigin(noteField, generatedNote)
    val receiptTime = rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(originalTime ?: initialDraftTime ?: LocalDateTime.now().format(transactionTimeFormatter))
    }
    var time by (sharedTime ?: receiptTime)
    val localTags = rememberSaveable(
        originalId,
        expenseId,
        draftId,
        stateSaver = listSaver<List<String>, String>(save = { it }, restore = { it }),
    ) {
        mutableStateOf(
            editing?.tags?.map { it.name }
                ?: initialDraftPayload?.tagNames
                ?: emptyList(),
        )
    }
    var selectedTags by (sharedTags ?: localTags)
    var moreInfoExpanded by rememberSaveable(originalId, expenseId, draftId) {
        mutableStateOf(
            editing?.tags?.isNotEmpty() == true,
        )
    }
    var openingDate by rememberSaveable(originalId, expenseId, draftId, accountId) {
        mutableStateOf(LocalDate.now().minusDays(1).toString())
    }
    val openingAmountField = rememberDraftText(originalId, expenseId, draftId, accountId)
    var openingAmount by openingAmountField
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingSummary by remember { mutableStateOf("") }
    val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val account = accountId.toLongOrNull()?.let(accountsById::get)
    val accountChoices = state.accounts.filter {
        !it.archived || it.id.toString() == accountId
    }
    val seededOption = remember(expense, state.categories) {
        expense?.transaction?.let { seedTx ->
            ReceiptExpenseOption(
                transaction = seedTx,
                categoryName = seedTx.categoryId?.let { id -> state.categories.firstOrNull { it.id == id }?.name },
                reimbursementStatus = expense.settlementCases.firstOrNull { it.value.kind == "REIMBURSEMENT" }?.value?.status,
                aaStatus = expense.settlementCases.firstOrNull { it.value.kind == "AA" }?.value?.status,
                aaReceived = expense.settlementCases.firstOrNull { it.value.kind == "AA" }?.allocatedMinor ?: 0L,
                reimbursementReceived = expense.settlementCases.firstOrNull { it.value.kind == "REIMBURSEMENT" }?.allocatedMinor ?: 0L,
                aaParticipants = expense.settlementCases.firstOrNull { it.value.kind == "AA" }?.value?.aaParticipants,
                aaRemaining = expense.settlementCases.firstOrNull { it.value.kind == "AA" }?.remainingMinor,
                reimbursementRemaining = expense.settlementCases.firstOrNull { it.value.kind == "REIMBURSEMENT" }?.remainingMinor,
                availableMinor = expense.expense?.temporaryNetMinor?.coerceAtLeast(0) ?: seedTx.settlementMinor,
            )
        }
    }
    val localOptionsState = remember(originalId, expenseId, draftId) { mutableStateOf<List<ReceiptExpenseOption>?>(null) }
    val localOptionsErrorState = remember(originalId, expenseId, draftId) { mutableStateOf<String?>(null) }
    val activeOptionsState = sharedOptions ?: localOptionsState
    val activeOptionsErrorState = sharedOptionsError ?: localOptionsErrorState
    LaunchedEffect(keepAllocations, originalId, expenseId, draftId, optionsReloadToken) {
        if (!keepAllocations && (activeOptionsState.value == null || optionsReloadToken > 0)) {
            try {
                activeOptionsErrorState.value = null
                activeOptionsState.value = model.receiptExpenseOptions()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                activeOptionsErrorState.value = failure.message ?: "可关联消费读取失败"
            }
        }
    }
    LaunchedEffect(activeOptionsErrorState.value) {
        activeOptionsErrorState.value?.let { error = it }
    }
    val loadedOptions = activeOptionsState.value
    val optionsLoading = !keepAllocations && loadedOptions == null && activeOptionsErrorState.value == null
    val effectiveOptions = loadedOptions ?: listOfNotNull(seededOption)
    val preservedLink = if (original != null && !keepAllocations) editing.links.singleOrNull() else null
    val preservedLinkedId = preservedLink?.expenseId
    val preservedFallbackTitle = preservedLink?.expenseDisplayTitle()
    val filteredOptions = filterReceiptExpenseOptions(effectiveOptions, type, preservedLinkedId)
        .filterNot { originalId != null && it.transaction.id == originalId }
    var saved by remember(originalId, expenseId, draftId) { mutableStateOf(false) }
    val finishSaved: () -> Unit = {
        saved = true
        done()
    }
    val selectedId = parts.singleOrNull()?.expenseId ?: targetId.toLongOrNull()
    val selectedOption = filteredOptions.firstOrNull { it.transaction.id == selectedId }
    val partInput = sharedPartInput ?: rememberPartInput(type, parts, draftId)
    var partText by partInput
    fun currentParts(): List<ReceiptPart> {
        val part = parts.singleOrNull() ?: return parts
        if (keepAllocations || partText == partAmount(parts)) return parts
        val updated = part.withAllocationInput(partText, type, selectedOption, aaEndChoices[part.expenseId])
        return if (part == updated) parts else listOf(updated)
    }
    // Keep the shared draft when switching tabs. Submit and draft export also read the live input.
    val displayedParts = currentParts()
    if (displayedParts !== parts) androidx.compose.runtime.SideEffect { parts = displayedParts }
    val singlePart = displayedParts.singleOrNull()
    val selectedTargetLabel = when {
        selectedId == null -> "暂不分配"
        selectedOption != null -> formatReceiptExpenseOption(selectedOption, type, hidden = false)
        preservedLinkedId != null && targetId == preservedLinkedId.toString() ->
            preservedFallbackTitle ?: "已关联消费"
        optionsLoading -> "正在加载可关联消费…"
        else -> "消费不可用，请重新选择"
    }
    var showExpensePicker by rememberSaveable(draftId) { mutableStateOf(false) }
    var expensePickerHoldDown by rememberSaveable(draftId) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sameLink = editing?.links?.singleOrNull()?.takeIf { it.expenseId.toString() == targetId && type == original?.type }
    val localEndSettlement = rememberSaveable(type, targetId, draftId) {
        mutableStateOf(initialDraftPayload?.receiptEndOverride?.takeIf {
            isAutomationDraft && type == initialDraftPayload.transactionType &&
                targetId == initialDraftPayload.receiptExpenseId?.toString()
        })
    }
    var endOverride by (sharedEndSettlement ?: localEndSettlement)
    val occurred = runCatching { LocalDateTime.parse(time, transactionTimeFormatter).atZone(ZoneId.systemDefault()) }.getOrNull()
    val effectiveOccurredAt = if (original != null && time == originalTime) original.occurredAt else occurred?.toInstant()?.toEpochMilli()
    val beforeOpening = account != null && effectiveOccurredAt != null && effectiveOccurredAt < account.openingAt
    val receiptMinor = runCatching { Money.parse(amount) }.getOrNull()
    val allocationMinor = runCatching { Money.parse(allocated) }.getOrNull()
    fun defaultFor(received: Long): Long {
        if (sameLink != null) return received
        val available = selectedOption?.let { option ->
            if (original != null || (type == "AA_RECEIPT" && option.aaRemaining == null)) option.availableMinor
            else option.suggested(type)
        } ?: expense?.expense?.temporaryNetMinor?.coerceAtLeast(0)
        return available?.let { minOf(received, it) } ?: received
    }
    val defaultAssigned = receiptMinor?.let(::defaultFor)
    val proposed = if (allocated.isBlank()) defaultAssigned else allocationMinor
    val prior = sameLink?.amountMinor ?: 0L
    fun shouldEnd(assigned: Long?) = parts.isEmpty() && targetId != "none" &&
        (endOverride ?: (selectedOption?.suggestEnd(type, assigned ?: 0L, prior) == true))
    val receiptTypeChoices = when {
        isAutomationDraft || expense == null -> listOf("REFUND" to "退款", "REBATE" to "商品返利", "REIMBURSEMENT" to "报销到账", "AA_RECEIPT" to "AA 回款")
        settlementOnly -> openSettlementReceiptTypes
        else -> listOf("REFUND" to "退款", "REBATE" to "商品返利")
    }
    fun buildReceiptDraftPayload(
        confirmedAmountMinor: Long? = null,
        confirmedOccurredAt: Long? = null,
        confirmedOffsetMin: Int? = null,
        confirmedPrecision: String? = null,
        confirmedExpenseId: Long? = targetId.toLongOrNull(),
        confirmedAllocatedMinor: Long? = null,
    ): AutomationDraftPayload {
        val effectiveReceiptType = type.takeIf { it in dev.count.ledger.data.receiptTypes }
            ?: dev.count.ledger.automation.WeChatPaymentParser.TX_TYPE_REFUND
        val base = initialDraftPayload ?: AutomationDraftPayload(
            operationKey = operationKey,
            transactionType = effectiveReceiptType,
            occurredAt = automationDraft?.captureAt ?: System.currentTimeMillis(),
            utcOffsetMin = ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds / 60,
        )
        val parts = currentParts()
        val parsedAmount = confirmedAmountMinor ?: draftAmountMinor(amountState.text.toString(), base.amountMinor)
        val selectedAcc = accountId.toLongOrNull()
        val trimmedNote = note.trim().ifEmpty { null }
        val parsedTimeZone = runCatching {
            val local = LocalDateTime.parse(time, transactionTimeFormatter)
            val offsets = ZoneId.systemDefault().rules.getValidOffsets(local)
            if (offsets.size == 1) {
                val zoned = local.atOffset(offsets.single())
                zoned.toInstant().toEpochMilli() to (zoned.offset.totalSeconds / 60)
            } else null
        }.getOrNull()
        val timeChanged = initialDraftTime != null && time != initialDraftTime
        val finalOccurredAt = confirmedOccurredAt
            ?: if (!timeChanged && base.occurredAt > 0L) base.occurredAt else parsedTimeZone?.first ?: base.occurredAt
        val finalOffset = confirmedOffsetMin
            ?: if (!timeChanged) base.utcOffsetMin else parsedTimeZone?.second ?: base.utcOffsetMin
        val finalPrecision = confirmedPrecision
            ?: (if (timeChanged) "MINUTE" else base.timePrecision)
                .takeIf { it in setOf("EXACT", "MINUTE", "DAY") }
            ?: "MINUTE"
        val resolvedExpenseId = if (keepAllocations) null else confirmedExpenseId
        val resolvedAllocated = if (resolvedExpenseId == null) {
            null
        } else {
            confirmedAllocatedMinor
                ?: allocated.trim().takeIf { it.isNotEmpty() }?.let { runCatching { Money.parse(it) }.getOrNull() }
                ?: parsedAmount?.let(::defaultFor)
        }
        val resolvedEndSettlement = resolvedExpenseId != null &&
            effectiveReceiptType in setOf("REIMBURSEMENT", "AA_RECEIPT") &&
            shouldEnd(resolvedAllocated)
        val cleanTags = selectedTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val edited = buildSet {
            addAll(base.editedFields)
            if (base.transactionType != effectiveReceiptType) {
                add(DraftFieldKeys.TRANSACTION_TYPE)
            }
            if (parsedAmount != base.amountMinor || (amount.isBlank() && base.amountMinor != null)) add(DraftFieldKeys.AMOUNT)
            if (selectedAcc != base.accountId) add(DraftFieldKeys.ACCOUNT)
            if (timeChanged) add(DraftFieldKeys.OCCURRED_AT)
            if (trimmedNote != base.note) add(DraftFieldKeys.NOTE)
            if (parts != base.receiptParts) add(DraftFieldKeys.RECEIPT_ALLOCATED_MINOR)
            if (resolvedExpenseId != base.receiptExpenseId) add(DraftFieldKeys.RECEIPT_EXPENSE_ID)
            if (resolvedAllocated != base.receiptAllocatedMinor) add(DraftFieldKeys.RECEIPT_ALLOCATED_MINOR)
            if (resolvedEndSettlement != base.receiptEndSettlement) add(DraftFieldKeys.RECEIPT_END_SETTLEMENT)
            if (cleanTags != base.tagNames) add(DraftFieldKeys.TAGS)
        }
        val nextAmountStatus = when {
            DraftFieldKeys.AMOUNT in edited && parsedAmount != null -> AmountExtractionStatus.EXACT
            DraftFieldKeys.AMOUNT in edited && parsedAmount == null -> AmountExtractionStatus.MISSING
            parsedAmount != null && base.amountStatus == AmountExtractionStatus.EXACT -> AmountExtractionStatus.EXACT
            else -> base.amountStatus
        }
        return base.copy(
            operationKey = operationKey,
            transactionType = effectiveReceiptType,
            amountMinor = parsedAmount,
            amountStatus = nextAmountStatus,
            accountId = selectedAcc,
            toAccountId = null,
            categoryId = null,
            occurredAt = finalOccurredAt,
            utcOffsetMin = finalOffset,
            timePrecision = finalPrecision,
            timeEvidenced = base.timeEvidenced,
            note = trimmedNote,
            items = emptyList(),
            markReimbursement = false,
            markAa = false,
            reimbursementExpectedMinor = null,
            aaExpectedMinor = null,
            aaParticipants = null,
            reimbursementPercent = null,
            excludeFromStats = false,
            excludeFromBudget = false,
            receiptParts = parts,
            receiptExpenseId = resolvedExpenseId,
            receiptAllocatedMinor = resolvedAllocated,
            receiptEndSettlement = resolvedEndSettlement,
            receiptEndSuggested = effectiveReceiptType == "AA_RECEIPT" && resolvedExpenseId != null && endOverride == null,
            noteAutoGenerated = noteAutoGenerated && trimmedNote != null,
            accountSuggestedByMemory = if (DraftFieldKeys.ACCOUNT in edited) false else base.accountSuggestedByMemory,
            categorySuggestedByMemory = false,
            noteSuggestedByMemory = false,
            tagNames = cleanTags,
            editedFields = edited,
        ).withExplicitAaEndChoices(aaEndChoices.keys)
    }
    if (isAutomationDraft) {
        androidx.compose.runtime.SideEffect { registerDraftReader { buildReceiptDraftPayload() } }
    }
    fun submitReceipt() {
        if (saved) return
        error = null
        try {
            val selectedAccount = requireNotNull(account) { "请选择收款账户" }
            val received = Money.parse(amountState.text.toString())
            require(received > 0) { "实收金额必须大于0" }
            val localTime = LocalDateTime.parse(time, transactionTimeFormatter)
            val offsets = if (original != null && time == originalTime) {
                listOf(ZoneOffset.ofTotalSeconds(original.utcOffsetMin * 60))
            } else ZoneId.systemDefault().rules.getValidOffsets(localTime)
            require(offsets.size == 1) { "到账时间不存在或存在时区歧义" }
            val at = localTime.atOffset(offsets.single())
            val unchangedDraftTime = isAutomationDraft && initialDraftTime != null && time == initialDraftTime && initialDraftPayload != null
            val occurredAt = if (unchangedDraftTime) {
                requireNotNull(initialDraftPayload).occurredAt
            } else {
                effectiveOccurredAt ?: at.toInstant().toEpochMilli()
            }
            val offsetMin = if (unchangedDraftTime) {
                requireNotNull(initialDraftPayload).utcOffsetMin
            } else if (original != null && time == originalTime) {
                original.utcOffsetMin
            } else {
                at.offset.totalSeconds / 60
            }
            val timePrecision = if (unchangedDraftTime) {
                requireNotNull(initialDraftPayload).timePrecision
            } else if (original != null && time == originalTime) {
                original.timePrecision
            } else {
                "MINUTE"
            }
            val parts = currentParts()
            parts.checkedTotal(received)
            val target = if (keepAllocations) null else targetId.toLongOrNull()
            val assigned = if (keepAllocations || target == null) null else if (allocated.isNotBlank()) {
                Money.parse(allocated)
            } else defaultFor(received)
            require(assigned == null || (assigned > 0 && assigned <= received)) { "分配金额须为正且不超过实收" }
            if (target != null && type in listOf("REIMBURSEMENT", "AA_RECEIPT")) {
                val caseKind = if (type == "REIMBURSEMENT") "REIMBURSEMENT" else "AA"
                val caseStatus = selectedOption?.settlementStatus(type)
                    ?: expense?.settlementCases?.firstOrNull { it.value.kind == caseKind }?.value?.status
                val linkChanged = original == null || editing.links.singleOrNull()?.let { it.expenseId != target || it.amountMinor != assigned } != false
                require(!(linkChanged && caseStatus == "CLOSED" && sameLink == null)) { "事项已结束，请先前往消费详情重新打开，或选择暂不分配" }
                require(!((selectedOption != null || expense != null) && linkChanged && sameLink == null && caseStatus != "OPEN")) {
                    if (type == "REIMBURSEMENT") "请先将该消费标记为待报销，或选择暂不分配"
                    else "请先将该消费标记为待 AA，或选择暂不分配"
                }
            }
            val opening = if (occurredAt < selectedAccount.openingAt) {
                val date = LocalDate.parse(openingDate).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                require(date < selectedAccount.openingAt && date <= occurredAt) { "新期初须早于原期初且不晚于到账" }
                OpeningConfirmation(selectedAccount.version, date, Money.parse(openingAmount))
            } else null
            val save: () -> Unit = if (automationDraft != null) {
                val confirmedPayload = buildReceiptDraftPayload(
                    confirmedAmountMinor = received,
                    confirmedOccurredAt = occurredAt,
                    confirmedOffsetMin = offsetMin,
                    confirmedPrecision = timePrecision,
                    confirmedExpenseId = target,
                    confirmedAllocatedMinor = assigned,
                )
                val action: () -> Unit = {
                    if (!saved) model.confirmAutomationDraft(
                        taskId = automationDraft.id,
                        version = automationDraft.version,
                        payload = confirmedPayload,
                        opening = opening,
                        done = finishSaved,
                    )
                }
                action
            } else {
                val draft = ReceiptDraft(
                    operationKey,
                    type,
                    selectedAccount.id,
                    received,
                    occurredAt,
                    offsetMin,
                    target,
                    assigned,
                    note,
                    timePrecision,
                    parts = parts,
                    keepAllocations = keepAllocations,
                    endSettlement = shouldEnd(assigned),
                    tagNames = selectedTags,
                )
                val action: () -> Unit = {
                    if (!saved) {
                        if (original == null) model.saveReceipt(draft, opening, finishSaved)
                        else model.editReceipt(original.id, original.version, draft, opening, finishSaved)
                    }
                }
                action
            }
            if (opening == null) save() else {
                pendingSave = save
                pendingSummary = "${selectedAccount.name} 期初将前移至 ${openingDate}（余额 ${if (state.hidden) "****" else Money.formatDisplay(opening.openingMinor)}），并与到账一起保存。"
                confirm = true
            }
        } catch (exception: Exception) {
            error = exception.message ?: "请检查到账信息"
        }
    }
    val draftAmountWarning = if (isAutomationDraft) {
        when (initialDraftPayload?.amountStatus) {
            AmountExtractionStatus.AMBIGUOUS -> "识别到多个金额，请核对"
            AmountExtractionStatus.MISSING -> "未识别到金额，请补充"
            else -> null
        }
    } else null
    val quickAddAccount = LocalQuickAddAccount.current
    LaunchedEffect(quickAddAccount?.createdAccount) {
        val token = quickAddAccount?.createdAccount ?: return@LaunchedEffect
        val slot = token.substringBefore(':')
        val newId = token.substringAfter(':').toLongOrNull() ?: return@LaunchedEffect
        if (slot == "receipt") {
            accountId = newId.toString()
            quickAddAccount.clearCreated()
        }
    }
    RecordingForm(
        saveLabel = if (isAutomationDraft) "确认入账" else "保存",
        enabled = !busy && !saved,
        error = error,
        save = ::submitReceipt,
        amount = amountState,
        amountLabel = "实收金额",
        amountWarning = draftAmountWarning,
        header = {
            header()
            draftBanner(type)
        },
    ) {
        if (initialParts.isEmpty() && (original == null || allowTypeConversion || onBlockedTypeChange != null)) {
            Card(insideMargin = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                ChoiceField("到账类型", type, receiptTypeChoices, inCard = false, compact = true) { nextType ->
                    if (nextType == type) return@ChoiceField
                    if (original != null && !allowTypeConversion) {
                        onBlockedTypeChange?.invoke()
                        return@ChoiceField
                    }
                    type = nextType
                    parts = emptyList()
                    aaEndChoices = emptyMap()
                    endOverride = null
                    if (isAutomationDraft) {
                        val updatedNote = resolveAutomationReceiptSubtypeNoteChange(
                            currentNote = note,
                            noteAutoGenerated = noteAutoGenerated,
                            merchant = initialDraftPayload?.merchant,
                            nextReceiptType = nextType,
                        )
                        note = updatedNote.note
                        generatedNote.value = updatedNote.note.takeIf { updatedNote.autoGenerated }
                    }
                    error = null
                    if (targetId != "none" && effectiveOptions.none { it.transaction.id.toString() == targetId && it.isSelectableFor(nextType) }) {
                        targetId = "none"
                        allocated = ""
                    }
                }
            }
        }
        RecordingChoicePair(
            first = { modifier, compact ->
                ChoiceField(
                    label = "收款账户",
                    value = accountId,
                    choices = accountChoices.map { it.id.toString() to it.name },
                    inCard = !compact,
                    modifier = modifier,
                    compact = compact,
                    singleLineValue = true,
                    highlightEmpty = automationDraft != null,
                    emptyLabel = if (automationDraft != null) "待选账户" else "请选择",
                    emptyActionLabel = if (quickAddAccount != null) "＋ 添加账户" else null,
                    onEmptyAction = quickAddAccount?.let { host -> { host.requestAdd("receipt") } },
                    emptySheetHint = if (accountChoices.isEmpty() && state.accounts.any { it.archived }) {
                        "当前账户均已停用，可前往账户页重新启用，或直接新增账户。"
                    } else null,
                    accountsById = accountsById,
                ) { selectedId ->
                    accountId = selectedId
                    openingDate = LocalDate.now().minusDays(1).toString()
                    openingAmount = ""
                }
            },
            second = { modifier, compact ->
                DateTimePickerField(time, "到账时间", includeTime = true, modifier = modifier,
                    compact = compact, shortDate = !compact) { time = it }
            },
        )
        Card(insideMargin = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            val emptyHint = if (!keepAllocations && loadedOptions != null && filteredOptions.isEmpty()) {
                when (type) {
                    "REIMBURSEMENT" -> "暂无待报销支出，可暂不分配或先在原支出开启待报销"
                    "AA_RECEIPT" -> "暂无待 AA 支出，可暂不分配或先在原支出开启待 AA"
                    else -> "暂无可关联支出，可暂不分配"
                }
            } else null
            when {
                original == null -> {
                    val seed = selectedOption?.takeIf { parts.isEmpty() }?.let { option ->
                        val value = if (allocated.isBlank()) proposed ?: option.suggested(type) else allocationMinor ?: 0L
                        ReceiptPart(option.transaction.id, value.coerceAtLeast(0L), option.transaction.version,
                            endOverride ?: option.suggestEnd(type, value))
                    }
                    ReceiptPartsEditor(type, receiptMinor, filteredOptions, displayedParts, busy,
                        onChange = {
                            aaEndChoices = aaEndChoices.retainAaEndChoices(it, targetId.toLongOrNull(),
                                endOverride.takeIf { type == "AA_RECEIPT" })
                            parts = it
                            partText = partAmount(it)
                            targetId = "none"
                            allocated = ""
                            endOverride = null
                            error = null
                        },
                        seed = seed, targetId = targetId.toLongOrNull(), loading = optionsLoading,
                        aaEndChoices = aaEndChoices,
                        onAaEndChoice = { ids, end -> aaEndChoices = aaEndChoices + ids.associateWith { end } },
                        entrySummary = when {
                            selectedId != null -> selectedTargetLabel
                            emptyHint != null -> emptyHint
                            else -> "暂不分配 · 可选一笔或多笔"
                        },
                        onSingle = { id ->
                            if (targetId != id.toString()) {
                                parts = emptyList()
                                aaEndChoices = emptyMap()
                                targetId = id.toString()
                                allocated = ""
                                endOverride = null
                            }
                            error = null
                        },
                    )
                }
                multipleAllocations -> BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "已关联多笔消费",
                    summary = "点击前往「管理分配」修改归属",
                    enabled = !busy && onManageAllocations != null,
                    endActions = { FormChoiceChevron() },
                    onClick = { onManageAllocations?.invoke(original.id) },
                )
                hasCandidates -> BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "存在恢复关联候选",
                    summary = "点击前往「管理分配」处理归属",
                    enabled = !busy && onManageAllocations != null,
                    endActions = { FormChoiceChevron() },
                    onClick = { onManageAllocations?.invoke(original.id) },
                )
                else -> {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "关联原消费",
                        summary = emptyHint,
                        holdDownState = expensePickerHoldDown,
                        modifier = Modifier.testTag("关联原消费"),
                        onClick = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            expensePickerHoldDown = true
                            showExpensePicker = true
                        },
                        endActions = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    selectedTargetLabel,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp),
                                )
                                FormChoiceChevron()
                            }
                        },
                    )
                    LinkedExpensePickerSheet(
                        show = showExpensePicker,
                        title = "关联原消费",
                        options = filteredOptions,
                        receiptType = type,
                        selectedId = targetId.toLongOrNull(),
                        hidden = false,
                        onDismissRequest = { showExpensePicker = false },
                        onDismissFinished = { expensePickerHoldDown = false },
                        onSelect = { pickedId ->
                            val nextTarget = pickedId?.toString() ?: "none"
                            if (nextTarget != targetId) {
                                endOverride = null
                            }
                            targetId = nextTarget
                            if (nextTarget == "none") allocated = ""
                            error = null
                        },
                        allowNone = true,
                        preservedFallbackTitle = preservedFallbackTitle,
                        preservedFallbackId = if (loadedOptions == null) preservedLinkedId else null,
                        loading = optionsLoading,
                    )
                }
            }
            if (!keepAllocations && selectedId != null) {
                // A batch return or restored draft may contain one versioned part. Show the same
                // compact fields, but keep that part (including its original version) on save.
                val singleEnd = singlePart?.endSettlement ?: shouldEnd(proposed)
                fun changeEnd(value: Boolean) {
                    if (singlePart == null) {
                        endOverride = value
                    } else {
                        if (type == "AA_RECEIPT") aaEndChoices = aaEndChoices + (singlePart.expenseId to value)
                        parts = listOf(singlePart.copy(endSettlement = value))
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                Box(Modifier.padding(horizontal = CountUiDefaults.CardInset, vertical = CountUiDefaults.ListSpacing)) {
                    if (singlePart == null) {
                        FormText(allocatedField, "分配金额（可留空）", KeyboardType.Decimal)
                    } else {
                        FormText(partInput, "分配金额", KeyboardType.Decimal)
                    }
                }
                if (type in listOf("REIMBURSEMENT", "AA_RECEIPT")) {
                    val caseKind = if (type == "REIMBURSEMENT") "REIMBURSEMENT" else "AA"
                    val caseStatus = selectedOption?.settlementStatus(type)
                        ?: expense?.settlementCases?.firstOrNull { it.value.kind == caseKind }?.value?.status
                    if (caseStatus == "OPEN") {
                        val label = if (type == "REIMBURSEMENT") "结束报销" else "结束 AA"
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BasicComponent(title = label, insideMargin = CountUiDefaults.RowPadding,
                            summary = selectedOption?.progress(type, (singlePart?.amountMinor ?: proposed)?.takeIf { it > 0 }, prior),
                            onClick = { changeEnd(!singleEnd) }, enabled = !busy, endActions = {
                            Switch(
                                checked = singleEnd,
                                enabled = !busy,
                                onCheckedChange = ::changeEnd,
                                modifier = Modifier.semantics { contentDescription = label },
                            )
                        })
                    } else if (caseStatus == "CLOSED" && sameLink == null) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        Text(
                            "事项已结束，请先前往消费详情重新打开，或选择暂不分配。",
                            color = MiuixTheme.colorScheme.error,
                            style = MiuixTheme.textStyles.body2,
                            modifier = Modifier.padding(CountUiDefaults.RowPadding),
                        )
                    }
                }
            }
            if (keepAllocations || selectedId != null) {
                val amountToAssign = if (keepAllocations) editing?.allocatedMinor else
                    (singlePart?.amountMinor ?: proposed)?.takeIf { it > 0L }
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "实收 · 分配",
                    endActions = {
                        Text(
                            "${receiptMinor?.let(Money::formatDisplay) ?: "待填写"} · ${amountToAssign?.let(Money::formatDisplay) ?: "待填写"}",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    },
                )
            }
        }
        if (beforeOpening) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                Text(
                    "早于期初，请确认更早期初日期与余额",
                    color = MiuixTheme.colorScheme.error,
                    style = MiuixTheme.textStyles.body2,
                    modifier = Modifier.padding(CountUiDefaults.RowPadding),
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                DateTimePickerField(openingDate, "新期初日期", includeTime = false, compact = true, onValueChange = { openingDate = it })
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                Box(Modifier.padding(horizontal = CountUiDefaults.CardInset, vertical = CountUiDefaults.ListSpacing)) {
                    FormText(openingAmountField, "新期初金额", KeyboardType.Decimal)
                }
                Text(
                    "不含该日及之后交易",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(start = CountUiDefaults.CardInset, end = CountUiDefaults.CardInset, bottom = CountUiDefaults.ListSpacing),
                )
            }
        }
        MoreRecordingInfo(
            noteField, moreInfoExpanded, { moreInfoExpanded = it },
            useSheet = original == null,
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                LightweightTagSelector(
                    selectedTags = selectedTags,
                    existingTags = state.tags,
                    enabled = !busy,
                    onToggle = { tag ->
                        selectedTags = if (tag in selectedTags) selectedTags - tag else selectedTags + tag
                    },
                )
            }
        }
    }
    CountGlassDialog(show = confirm, title = "确认前移期初", summary = pendingSummary, onDismissRequest = { confirm = false }) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { confirm = false }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认并保存",
                onClick = { confirm = false; pendingSave?.invoke() },
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun partAmount(rows: List<ReceiptPart>) =
    rows.singleOrNull()?.amountMinor?.takeIf { it > 0L }?.let(Money::format).orEmpty()

@Composable
internal fun rememberPartInput(type: String, parts: List<ReceiptPart>, draftId: String?) =
    rememberDraftText(type, parts.singleOrNull()?.expenseId, draftId) { partAmount(parts) }
