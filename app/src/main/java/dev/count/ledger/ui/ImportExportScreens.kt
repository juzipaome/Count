package dev.count.ledger.ui

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.LedgerApplication
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.Category
import dev.count.ledger.data.MemoryRuleMatcher
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.spreadsheet.AccountResolution
import dev.count.ledger.spreadsheet.CategoryResolution
import dev.count.ledger.spreadsheet.ExportDateRange
import dev.count.ledger.spreadsheet.ExportOptions
import dev.count.ledger.spreadsheet.ImportOpeningRequirement
import dev.count.ledger.spreadsheet.ImportPlan
import dev.count.ledger.spreadsheet.ImportRowKind
import dev.count.ledger.spreadsheet.LedgerXlsxExporter
import dev.count.ledger.spreadsheet.MissingAccountEntry
import dev.count.ledger.spreadsheet.MissingCategoryEntry
import dev.count.ledger.spreadsheet.MissingCategoryKey
import dev.count.ledger.spreadsheet.PlannedImportRow
import dev.count.ledger.spreadsheet.RefundHandlingMode
import dev.count.ledger.spreadsheet.RefundTarget
import dev.count.ledger.spreadsheet.TableImportCommitter
import dev.count.ledger.spreadsheet.TableImportParsers
import dev.count.ledger.spreadsheet.TableImportPlanner
import dev.count.ledger.spreadsheet.copyStreamBounded
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.glass.GlassScrollableTabRow

private val xlsxFileDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)
private val previewTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
private val previewDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

private val importAssetTypeOptions = listOf(
    "CASH" to "现金",
    "BANK" to "储蓄卡",
    "WALLET" to "电子钱包",
    "PLATFORM" to "平台账户",
    "OTHER" to "其他资产",
)

private enum class ExportRangeMode(val key: String, val label: String) {
    ALL("ALL", "全部时间"),
    MONTH("MONTH", "指定月份"),
    CUSTOM("CUSTOM", "自定义日期区间"),
}

private enum class PrecheckFilter(val label: String) {
    ALL("全部"),
    SELECTED("已勾选"),
    NEEDS_ACTION("需处理"),
    REFUND("退款"),
    DUPLICATE("重复"),
    SKIPPED("已跳过"),
}

@Composable
internal fun ImportExportScreen(
    model: FoundationViewModel,
    state: FoundationState,
    externalBusy: Boolean,
    clearPrecheckSignal: Int,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as LedgerApplication }
    val scope = rememberCoroutineScope()

    var busyLabel by remember { mutableStateOf<String?>(null) }
    val working = externalBusy || busyLabel != null

    var exportModeKey by rememberSaveable { mutableStateOf(ExportRangeMode.ALL.key) }
    var exportMonthYear by rememberSaveable { mutableIntStateOf(YearMonth.now().year) }
    var exportMonthValue by rememberSaveable { mutableIntStateOf(YearMonth.now().monthValue) }
    var showMonthPicker by rememberSaveable { mutableStateOf(false) }
    var customStartDate by rememberSaveable { mutableStateOf(LocalDate.now().withDayOfMonth(1).toString()) }
    var customEndDate by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var includeTrash by rememberSaveable { mutableStateOf(false) }
    var showHiddenExportWarning by rememberSaveable { mutableStateOf(false) }

    val activePlan by model.activeImportPlan.collectAsStateWithLifecycle()
    val existingExpenseTargets by model.activeImportDbExpenses.collectAsStateWithLifecycle()

    LaunchedEffect(clearPrecheckSignal) {
        if (clearPrecheckSignal > 0 && activePlan != null && !working) {
            model.clearActiveImportPlan()
        }
    }

    PageBackHandler(CountRoute.ImportExport, activePlan != null || working) {
        if (!working) {
            model.clearActiveImportPlan()
        }
    }

    fun runTask(label: String, work: suspend () -> Unit) {
        if (working) return
        busyLabel = label
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onShowMessage(error.message ?: "操作失败，请重试")
            } finally {
                busyLabel = null
            }
        }
    }

    fun currentExportRange(): ExportDateRange = when (exportModeKey) {
        ExportRangeMode.MONTH.key -> ExportDateRange.Month(YearMonth.of(exportMonthYear, exportMonthValue))
        ExportRangeMode.CUSTOM.key -> {
            val start = LocalDate.parse(customStartDate)
            val end = LocalDate.parse(customEndDate)
            require(!start.isAfter(end)) { "开始日期不能晚于结束日期" }
            ExportDateRange.Custom(start, end)
        }
        else -> ExportDateRange.All
    }

    fun <P, T> runSafCreateDocumentTask(
        uri: Uri,
        label: String,
        tempPrefix: String,
        prepareOnMain: () -> P,
        generateOnIo: suspend (File, P) -> T,
        onSuccess: (T) -> Unit,
    ) {
        if (working || !scope.isActive) {
            val wasWorking = working
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    when {
                        wasWorking && deleted -> onShowMessage("当前有操作正在进行，请稍候")
                        wasWorking && !deleted -> onShowMessage("当前有操作正在进行，且未能自动清理已创建的空白目标文件，请手动检查删除")
                        !deleted -> onShowMessage("页面已退出，未能自动清理已创建的空白目标文件，请手动检查删除")
                    }
                }
            }
            return
        }
        busyLabel = label
        val tempFileRef = AtomicReference<File?>(null)
        val writtenRef = AtomicBoolean(false)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failureMessage: String? = null
            try {
                val prepared = prepareOnMain()
                val res = withContext(Dispatchers.IO) {
                    val file = File.createTempFile(tempPrefix, ".xlsx", context.cacheDir)
                    tempFileRef.set(file)
                    val outVal = generateOnIo(file, prepared)
                    val stream = try {
                        context.contentResolver.openOutputStream(uri, "wt")
                    } catch (_: IllegalArgumentException) {
                        context.contentResolver.openOutputStream(uri)
                    } catch (_: UnsupportedOperationException) {
                        context.contentResolver.openOutputStream(uri)
                    } ?: throw IOException("无法打开目标写入文件")
                    stream.use { out ->
                        file.inputStream().use { input ->
                            input.copyTo(out)
                        }
                        out.flush()
                    }
                    writtenRef.set(true)
                    outVal
                }
                onSuccess(res)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failureMessage = error.message ?: "操作失败，请重试"
            } finally {
                busyLabel = null
                withContext(NonCancellable) {
                    val deleted = withContext(Dispatchers.IO) {
                        tempFileRef.get()?.let { file -> runCatching { file.delete() } }
                        if (!writtenRef.get()) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
                        } else {
                            true
                        }
                    }
                    val errMsg = failureMessage
                    when {
                        errMsg != null && !deleted ->
                            onShowMessage("$errMsg（目标文件未能自动删除，可能残留空白或半成品文件，请手动清理）")
                        errMsg != null -> onShowMessage(errMsg)
                        !writtenRef.get() && !deleted ->
                            onShowMessage("导出已取消，但目标文件未能自动删除，可能残留空白或半成品文件，请手动清理")
                    }
                }
            }
        }
    }

    val exportXlsxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runSafCreateDocumentTask(
            uri = uri,
            label = "正在导出 XLSX 账单表格…",
            tempPrefix = "count-export-",
            prepareOnMain = { ExportOptions(range = currentExportRange(), includeTrash = includeTrash) },
            generateOnIo = { file, options ->
                file.outputStream().use { tempOut ->
                    LedgerXlsxExporter.exportLedger(
                        database = app.database,
                        options = options,
                        output = tempOut,
                        writeGate = app.writeGate,
                    )
                }
            },
            onSuccess = { result ->
                onShowMessage("导出完成：账单 ${result.transactionCount} 笔、关联 ${result.allocationCount} 条、账户 ${result.accountCount} 个")
            },
        )
    }

    val templateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runSafCreateDocumentTask(
            uri = uri,
            label = "正在生成标准导入模板…",
            tempPrefix = "count-template-",
            prepareOnMain = {},
            generateOnIo = { file, _ ->
                file.outputStream().use { tempOut ->
                    LedgerXlsxExporter.writeStandardTemplate(tempOut)
                }
            },
            onSuccess = {
                onShowMessage("标准导入模板已保存")
            },
        )
    }

    val openImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runTask("正在解析表格并执行去重预检…") {
            val displayName = resolveDocumentDisplayName(context.contentResolver, uri) ?: "import"
            val (plan, dbExpenses) = withContext(Dispatchers.IO) {
                val ext = if (displayName.endsWith(".csv", ignoreCase = true)) ".csv" else ".xlsx"
                val tempFile = File.createTempFile("count-import-", ext, context.cacheDir)
                try {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("无法读取所选文件")
                    input.use { stream ->
                        copyStreamBounded(stream, tempFile)
                    }
                    val parsed = TableImportParsers.parseSpreadsheetFile(tempFile, displayName)
                    val snapshot = TableImportPlanner.loadSnapshot(app.database, app.writeGate)
                    val builtPlan = TableImportPlanner.buildInitialPlan(snapshot, parsed)
                    val dbExps = snapshot.liveSummaries
                        .filter { it.transaction.type == "EXPENSE" }
                        .map { s ->
                            val tx = s.transaction
                            val title = tx.merchant?.trim()?.takeIf { it.isNotEmpty() }
                                ?: s.categoryName?.trim()?.takeIf { it.isNotEmpty() }
                                ?: "支出"
                            RefundTarget.ExistingExpense(
                                transactionId = tx.id,
                                title = title,
                                occurredAt = tx.occurredAt,
                                utcOffsetMin = tx.utcOffsetMin,
                                timePrecision = tx.timePrecision,
                                amountMinor = tx.settlementMinor,
                                version = tx.version,
                            )
                        }
                    builtPlan to dbExps
                } finally {
                    tempFile.delete()
                }
            }
            model.setActiveImportPlan(plan, dbExpenses)
        }
    }

    fun launchExportPicker() {
        try {
            currentExportRange()
            val stamp = LocalDateTime.now().format(xlsxFileDateFormatter)
            exportXlsxLauncher.launch("count-ledger-$stamp.xlsx")
        } catch (e: Exception) {
            onShowMessage(e.message ?: "请检查导出日期范围")
        }
    }

    val plan = activePlan
    if (plan == null) {
        ImportExportHubContent(
            working = working,
            busyLabel = busyLabel,
            exportModeKey = exportModeKey,
            onExportModeChange = { exportModeKey = it },
            exportMonth = YearMonth.of(exportMonthYear, exportMonthValue),
            onOpenMonthPicker = { showMonthPicker = true },
            customStartDate = customStartDate,
            onCustomStartChange = { customStartDate = it },
            customEndDate = customEndDate,
            onCustomEndChange = { customEndDate = it },
            includeTrash = includeTrash,
            onIncludeTrashChange = { includeTrash = it },
            onRequestExport = {
                try {
                    currentExportRange()
                    if (state.hidden) {
                        showHiddenExportWarning = true
                    } else {
                        launchExportPicker()
                    }
                } catch (e: Exception) {
                    onShowMessage(e.message ?: "请检查导出日期范围")
                }
            },
            onDownloadTemplate = {
                runCatching {
                    templateLauncher.launch("count-import-template.xlsx")
                }.onFailure {
                    onShowMessage("未找到系统文件管理器，请检查系统「文件」应用是否已启用")
                }
            },
            onPickImportFile = {
                runCatching {
                    openImportLauncher.launch(
                        arrayOf(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "text/csv",
                            "text/comma-separated-values",
                            "application/csv",
                            "text/plain",
                            "*/*",
                        ),
                    )
                }.onFailure {
                    onShowMessage("未找到系统文件管理器，请检查系统「文件」应用是否已启用")
                }
            },
        )
    } else {
        ImportPrecheckContent(
            plan = plan,
            state = state,
            existingExpenses = existingExpenseTargets,
            working = working,
            busyLabel = busyLabel,
            onPlanChange = model::updateActiveImportPlan,
            onCancel = model::clearActiveImportPlan,
            onCommit = { finalizedPlan, openingConfirmations ->
                runTask("正在原子写入账单…") {
                    val result = withContext(Dispatchers.IO) {
                        TableImportCommitter.commit(
                            database = app.database,
                            writeGate = app.writeGate,
                            plan = finalizedPlan,
                            openingConfirmations = openingConfirmations,
                        )
                    }
                    model.clearActiveImportPlan()
                    val extras = buildList {
                        if (result.createdAccountCount > 0) add("新建账户 ${result.createdAccountCount} 个")
                        if (result.createdCategoryCount > 0) add("新建分类 ${result.createdCategoryCount} 个")
                        if (result.linkedRefundCount > 0) add("关联退款 ${result.linkedRefundCount} 笔")
                    }
                    val suffix = if (extras.isEmpty()) "" else "（${extras.joinToString("，")}）"
                    onShowMessage("已成功导入 ${result.importedCount} 笔账单$suffix")
                }
            },
        )
    }

    YearMonthPickerSheet(
        show = showMonthPicker,
        initialYear = exportMonthYear,
        initialMonth = exportMonthValue,
        onDismissRequest = { showMonthPicker = false },
        onConfirm = { y, m ->
            exportMonthYear = y
            exportMonthValue = m
            showMonthPicker = false
        },
    )

    CountGlassDialog(
        show = showHiddenExportWarning,
        title = "确认导出明文余额",
        summary = "当前已隐藏余额，导出的 XLSX 将包含真实账户余额，确定继续？",
        onDismissRequest = { showHiddenExportWarning = false },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(
                text = "取消",
                onClick = { showHiddenExportWarning = false },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "继续导出",
                role = GlassDialogButtonRole.Primary,
                onClick = {
                    showHiddenExportWarning = false
                    launchExportPicker()
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ImportExportHubContent(
    working: Boolean,
    busyLabel: String?,
    exportModeKey: String,
    onExportModeChange: (String) -> Unit,
    exportMonth: YearMonth,
    onOpenMonthPicker: () -> Unit,
    customStartDate: String,
    onCustomStartChange: (String) -> Unit,
    customEndDate: String,
    onCustomEndChange: (String) -> Unit,
    includeTrash: Boolean,
    onIncludeTrashChange: (Boolean) -> Unit,
    onRequestExport: () -> Unit,
    onDownloadTemplate: () -> Unit,
    onPickImportFile: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .verticalScroll(rememberScrollState().trackPageScroll(), overscrollEffect = null)
            .padding(secondaryContentPadding()),
    ) {
        if (working) {
            BusyBannerCard(busyLabel ?: "正在处理…")
            Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("导出 Excel 表格")
            CountInfoIcon("表格内容", "包含账单明细、返还关联明细和账户汇总，金额保留两位小数。重新导入账单明细时可保留标签和计入标记。")
        }
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            ChoiceField(
                label = "导出范围",
                value = exportModeKey,
                choices = ExportRangeMode.entries.map { it.key to it.label },
                inCard = false,
                selected = onExportModeChange,
            )
            if (exportModeKey == ExportRangeMode.MONTH.key) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "选择月份",
                    summary = String.format(Locale.US, "%04d-%02d", exportMonth.year, exportMonth.monthValue),
                    enabled = !working,
                    endActions = { FormChoiceChevron() },
                    onClick = onOpenMonthPicker,
                )
            } else if (exportModeKey == ExportRangeMode.CUSTOM.key) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                DateTimePickerField(
                    value = customStartDate,
                    label = "开始日期",
                    includeTime = false,
                    compact = true,
                    onValueChange = onCustomStartChange,
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                DateTimePickerField(
                    value = customEndDate,
                    label = "结束日期",
                    includeTime = false,
                    compact = true,
                    onValueChange = onCustomEndChange,
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "包含回收站已删除账单",
                summary = "已删除账单会单独标记，不影响余额",
                enabled = !working,
                endActions = {
                    Switch(
                        checked = includeTrash,
                        enabled = !working,
                        onCheckedChange = onIncludeTrashChange,
                        modifier = Modifier
                            .testTag("开关-导出含回收站")
                            .semantics { stateDescription = if (includeTrash) "已开启" else "未开启" },
                    )
                },
                onClick = { if (!working) onIncludeTrashChange(!includeTrash) },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            Box(Modifier.fillMaxWidth().padding(CountUiDefaults.CardInset)) {
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    enabled = !working,
                    onClick = onRequestExport,
                    modifier = Modifier.fillMaxWidth().testTag("操作-导出XLSX"),
                ) {
                    Text("导出 XLSX 表格")
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "要保留报销、AA、返还关联和收入归类等完整账务状态，请使用「备份与恢复」。",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SectionTitle("导入账单")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "下载标准模板（.xlsx）",
                summary = "包含空白账单和填写说明",
                enabled = !working,
                modifier = Modifier.testTag("操作-下载标准模板"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = onDownloadTemplate,
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "选择表格文件导入",
                summary = "支持 Count 表（.xlsx / .csv）、微信（.xlsx / .csv）与支付宝（.csv）",
                enabled = !working,
                modifier = Modifier.testTag("操作-选择导入文件"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = onPickImportFile,
            )
        }
    }
}

@Composable
private fun ImportPrecheckContent(
    plan: ImportPlan,
    state: FoundationState,
    existingExpenses: List<RefundTarget.ExistingExpense>,
    working: Boolean,
    busyLabel: String?,
    onPlanChange: (ImportPlan) -> Unit,
    onCancel: () -> Unit,
    onCommit: (ImportPlan, Map<Long, OpeningConfirmation>) -> Unit,
) {
    var activeFilter by rememberSaveable(plan.batchId) { mutableStateOf(PrecheckFilter.ALL) }
    var showRefundModeSheet by remember { mutableStateOf(false) }
    var editingAccountKey by remember { mutableStateOf<String?>(null) }
    var accountSheetOpen by remember { mutableStateOf(false) }
    var editingCategoryKey by remember { mutableStateOf<MissingCategoryKey?>(null) }
    var categorySheetOpen by remember { mutableStateOf(false) }
    var editingRowIndex by remember { mutableStateOf<Int?>(null) }
    var rowEditSheetOpen by remember { mutableStateOf(false) }

    var showOpeningDialog by remember { mutableStateOf(false) }
    var openingRequirements by remember { mutableStateOf<List<ImportOpeningRequirement>>(emptyList()) }
    var openingDates by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    val openingBalances = remember { mutableMapOf<Long, TextFieldState>() }
    var openingError by remember { mutableStateOf<String?>(null) }

    val summary = remember(plan) { TableImportPlanner.computeSummary(plan) }
    val blockers = remember(plan, state.accounts) { TableImportPlanner.computeValidationBlockers(plan, state.accounts) }
    val hasRefundRows = remember(plan) { plan.rows.any { it.isRefundRow() && !it.selectionLocked } }
    val hasUnrestoredCountStates = remember(plan) {
        plan.format == dev.count.ledger.spreadsheet.ImportSourceFormat.COUNT_TEMPLATE &&
            (
                hasRefundRows ||
                    plan.rows.any { row ->
                        val tokens = row.parsed.rawStatusText.orEmpty()
                            .split(dev.count.ledger.spreadsheet.TableImportParsers.statusTokenSplitRegex)
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        tokens.any { token ->
                            token in setOf("待报销", "待AA", "超额异常", "关联冲突", "退款时间待核对") ||
                                token.startsWith("归类收入:") ||
                                token.startsWith("归类收入：")
                        }
                    }
                )
    }
    val filteredRows = remember(plan, activeFilter) {
        plan.rows.filter { row ->
            when (activeFilter) {
                PrecheckFilter.ALL -> true
                PrecheckFilter.SELECTED -> row.selected
                PrecheckFilter.NEEDS_ACTION -> needsAttention(row)
                PrecheckFilter.REFUND -> row.isRefundRow()
                PrecheckFilter.DUPLICATE -> row.kind in setOf(
                    ImportRowKind.DUPLICATE_EXISTING,
                    ImportRowKind.DUPLICATE_TRASH,
                    ImportRowKind.SUSPECTED_DUPLICATE,
                )
                PrecheckFilter.SKIPPED -> !row.selected
            }
        }
    }

    val batchExpenseTargets = remember(plan) {
        plan.rows.filter {
            it.selected && it.effectiveType() == "EXPENSE"
        }.map { r ->
            RefundTarget.BatchRow(
                rowIndex = r.parsed.rowIndex,
                title = r.merchant?.takeIf { it.isNotBlank() } ?: r.parsed.majorCategoryRaw ?: "本批支出",
                occurredAt = r.parsed.occurredAt,
                utcOffsetMin = r.parsed.utcOffsetMin,
                timePrecision = r.parsed.timePrecision,
                amountMinor = r.parsed.amountMinor,
            )
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .scrollEndHaptic()
                .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
                .testTag("导入预检列表"), state = rememberPageListState(), overscrollEffect = null,
            contentPadding = PaddingValues(
                start = CountUiDefaults.PagePadding,
                end = CountUiDefaults.PagePadding,
                top = countTopPadding() + CountUiDefaults.SectionSpacing,
                bottom = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
        ) {
            if (working) {
                item(key = "busy") { BusyBannerCard(busyLabel ?: "正在处理…") }
            }

            item(key = "summary") {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = CountUiDefaults.CardPadding) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "${plan.format.displayName} · ${plan.fileName}",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (plan.totalSheetCount > 1 && plan.sheetName.isNotBlank()) {
                            Text(
                                "工作表：${plan.sheetName}（共 ${plan.totalSheetCount} 个工作表）",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            "共 ${summary.totalRows} 行 · 已选 ${summary.selectedCount} 笔 · 跳过 ${summary.skippedCount} 笔 · 强去重 ${summary.duplicateCount} 笔",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        val parts = buildList {
                            if (summary.expenseCount > 0) add("支出 ${summary.expenseCount} 笔 ${summary.expenseTotalMinor?.let(Money::formatDisplay) ?: "溢出"}")
                            if (summary.incomeCount > 0) add("收入 ${summary.incomeCount} 笔 ${summary.incomeTotalMinor?.let(Money::formatDisplay) ?: "溢出"}")
                            if (summary.transferCount > 0) add("转账 ${summary.transferCount} 笔 ${summary.transferTotalMinor?.let(Money::formatDisplay) ?: "溢出"}")
                            if (summary.refundCount > 0) add("退款 ${summary.refundCount} 笔 ${summary.refundTotalMinor?.let(Money::formatDisplay) ?: "溢出"}")
                            if (summary.otherCount > 0) add("其他 ${summary.otherCount} 笔")
                        }
                        if (parts.isNotEmpty()) {
                            Text(
                                parts.joinToString(" · "),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                        if (plan.skippedRecognizedSheetNames.isNotEmpty()) {
                            Text(
                                "注意：文件还包含 ${plan.skippedRecognizedSheetNames.size} 个可识别账单工作表（${plan.skippedRecognizedSheetNames.joinToString("、")}），本次仅导入「${plan.sheetName}」，如需导入其余工作表请拆分后分别导入。",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }
                        if (hasUnrestoredCountStates) {
                            Text(
                                "提示：Count 表格回导仅恢复账单明细与计入标记，不会自动新建返还关联或还原结算事项 / 归类收入（退款行默认「留待处理退款」，完整迁移请使用加密备份）。",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            if (hasRefundRows || plan.format.platform != null) {
                item(key = "options") {
                    SectionTitle("导入策略")
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        var hasPrevRow = false
                        if (hasRefundRows) {
                            val totalRefundable = plan.rows.count { it.isRefundRow() && !it.selectionLocked }
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "退款处理方式",
                                summary = "当前：${plan.globalRefundMode.label}（共 $totalRefundable 笔退款，已关联原消费 ${summary.linkedRefundCount} 笔）",
                                enabled = !working,
                                modifier = Modifier.testTag("导入-退款策略选择"),
                                endActions = { FormChoiceChevron() },
                                onClick = { showRefundModeSheet = true },
                            )
                            hasPrevRow = true
                        }
                        if (plan.format.platform != null) {
                            if (hasPrevRow) {
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            }
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "自动打上来源标签（${plan.format.platform.shortName}）",
                                summary = "开启后为本次导入账单统一绑定「${plan.format.platform.shortName}」标签",
                                enabled = !working,
                                endActions = {
                                    Switch(
                                        checked = plan.addPlatformSourceTag,
                                        enabled = !working,
                                        onCheckedChange = { onPlanChange(plan.copy(addPlatformSourceTag = it)) },
                                        modifier = Modifier.testTag("开关-导入来源标签"),
                                    )
                                },
                                onClick = {
                                    if (!working) {
                                        onPlanChange(plan.copy(addPlatformSourceTag = !plan.addPlatformSourceTag))
                                    }
                                },
                            )
                        }
                    }
                }
            }

            if (plan.missingAccounts.isNotEmpty()) {
                item(key = "missing-accounts") {
                    SectionTitle("缺失账户映射（${plan.missingAccounts.size}）")
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        val hasUnresolved = plan.missingAccounts.values.any { it.resolution == AccountResolution.Unresolved }
                        if (hasUnresolved) {
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "一键按新建资产账户导入",
                                summary = "自动创建全部缺失账户（默认期初 0.00，日期为最早交易日）",
                                enabled = !working,
                                modifier = Modifier.testTag("操作-一键新建缺失账户"),
                                onClick = { onPlanChange(TableImportPlanner.createAllMissingAccounts(plan)) },
                            )
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        }
                        val entries = plan.missingAccounts.values.toList()
                        entries.forEachIndexed { idx, entry ->
                            if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = entry.rawName,
                                summary = describeAccountResolution(entry.resolution, state.hidden),
                                enabled = !working,
                                endActions = { FormChoiceChevron() },
                                onClick = {
                                    editingAccountKey = entry.rawName
                                    accountSheetOpen = true
                                },
                            )
                        }
                    }
                }
            }

            if (plan.missingCategories.isNotEmpty()) {
                item(key = "missing-categories") {
                    SectionTitle("缺失分类映射（${plan.missingCategories.size}）")
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        val hasUncat = plan.missingCategories.values.any { it.resolution == CategoryResolution.Uncategorized }
                        if (hasUncat) {
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "一键全部新建缺失分类",
                                summary = "保留原表格大类/小类结构并按对应收支方向新建",
                                enabled = !working,
                                modifier = Modifier.testTag("操作-一键新建缺失分类"),
                                onClick = { onPlanChange(TableImportPlanner.createAllMissingCategories(plan)) },
                            )
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        }
                        val entries = plan.missingCategories.values.toList()
                        entries.forEachIndexed { idx, entry ->
                            if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            val dirLabel = if (entry.key.direction == "INCOME") "收入" else "支出"
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "$dirLabel · ${entry.key.displayPath}",
                                summary = describeCategoryResolution(entry.resolution),
                                enabled = !working,
                                endActions = { FormChoiceChevron() },
                                onClick = {
                                    editingCategoryKey = entry.key
                                    categorySheetOpen = true
                                },
                            )
                        }
                    }
                }
            }

            item(key = "filters") {
                GlassScrollableTabRow(
                    tabs = PrecheckFilter.entries.map { it.label },
                    selectedIndex = activeFilter.ordinal,
                    onSelect = { activeFilter = PrecheckFilter.entries[it] },
                    backdrop = null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (filteredRows.isEmpty()) {
                item(key = "empty-filter") {
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "当前筛选下没有记录")
                    }
                }
            } else {
                items(filteredRows.chunked(40), key = { it.first().parsed.rowIndex }) { chunk ->
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        chunk.forEachIndexed { idx, row ->
                            if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            PrecheckRowItem(
                                row = row,
                                enabled = !working,
                                onToggleSelect = {
                                    onPlanChange(
                                        TableImportPlanner.updateRow(plan, row.parsed.rowIndex) { r ->
                                            val nextSelected = !r.selected
                                            if (r.isRefundRow() && !nextSelected) {
                                                r.copy(
                                                    selected = false,
                                                    refundMode = RefundHandlingMode.SKIP,
                                                    manualSelectionOverride = true,
                                                )
                                            } else if (r.isRefundRow() && nextSelected && r.refundMode == RefundHandlingMode.SKIP) {
                                                val restoredMode = if (plan.globalRefundMode != RefundHandlingMode.SKIP) {
                                                    plan.globalRefundMode
                                                } else {
                                                    RefundHandlingMode.LINK_EXPENSE
                                                }
                                                r.copy(
                                                    selected = true,
                                                    refundMode = restoredMode,
                                                    manualSelectionOverride = true,
                                                )
                                            } else {
                                                r.copy(
                                                    selected = nextSelected,
                                                    manualSelectionOverride = true,
                                                )
                                            }
                                        },
                                    )
                                },
                                onEditRow = {
                                    editingRowIndex = row.parsed.rowIndex
                                    rowEditSheetOpen = true
                                },
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = CountUiDefaults.PagePadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            blockers.firstOrNull()?.let { blocker ->
                Text(
                    blocker,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "重选文件",
                    onClick = onCancel,
                    enabled = !working,
                    modifier = Modifier.weight(0.38f),
                )
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    enabled = !working && blockers.isEmpty(),
                    onClick = {
                        val reqs = TableImportPlanner.computeOpeningRequirements(plan, state.accounts)
                        if (reqs.isEmpty()) {
                            onCommit(plan, emptyMap())
                        } else {
                            openingRequirements = reqs
                            openingDates = reqs.associate { it.account.id to it.maxAllowedDate.toString() }
                            openingBalances.clear()
                            openingError = null
                            showOpeningDialog = true
                        }
                    },
                    modifier = Modifier.weight(0.62f).testTag("操作-确认导入"),
                ) {
                    Text("确认导入（${summary.selectedCount} 笔）")
                }
            }
        }
    }

    // Global refund handling sheet
    CountGlassBottomSheet(
        show = showRefundModeSheet,
        title = "选择退款处理方式",
        onDismissRequest = { showRefundModeSheet = false },
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            RefundHandlingMode.entries.forEachIndexed { idx, mode ->
                if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = mode.label,
                    summary = mode.shortHint,
                    endActions = if (plan.globalRefundMode == mode) {
                        {
                            Icon(
                                MiuixIcons.Symbol.Ok.toImageVector(),
                                contentDescription = "已选择",
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else null,
                    onClick = {
                        onPlanChange(TableImportPlanner.applyGlobalRefundMode(plan, mode))
                        showRefundModeSheet = false
                    },
                )
            }
        }
    }

    // Missing account mapping sheet (kept mounted during dismissal for native exit animation)
    val accountEntry = editingAccountKey?.let { plan.missingAccounts[it] }
    AccountMappingSheet(
        show = accountSheetOpen && accountEntry != null,
        entry = accountEntry,
        allAccounts = state.accounts,
        existingMissingAccounts = plan.missingAccounts,
        amountsHidden = state.hidden,
        onDismissRequest = { accountSheetOpen = false },
        onDismissFinished = { if (!accountSheetOpen) editingAccountKey = null },
        onApply = { resolution ->
            accountEntry?.let {
                onPlanChange(TableImportPlanner.setMissingAccountMapping(plan, it.rawName, resolution))
            }
            accountSheetOpen = false
        },
    )

    // Missing category mapping sheet
    val catEntry = editingCategoryKey?.let { plan.missingCategories[it] }
    CategoryMappingSheet(
        show = categorySheetOpen && catEntry != null,
        entry = catEntry,
        categories = state.categories.filter { !it.archived },
        onDismissRequest = { categorySheetOpen = false },
        onDismissFinished = { if (!categorySheetOpen) editingCategoryKey = null },
        onApply = { resolution ->
            catEntry?.let {
                onPlanChange(TableImportPlanner.setMissingCategoryMapping(plan, it.key, resolution))
            }
            categorySheetOpen = false
        },
    )

    // Per-row edit sheet
    val rowToEdit = editingRowIndex?.let { idx -> plan.rows.firstOrNull { it.parsed.rowIndex == idx } }
    RowEditSheet(
        show = rowEditSheetOpen && rowToEdit != null,
        row = rowToEdit,
        plan = plan,
        state = state,
        batchExpenses = rowToEdit?.let { target -> batchExpenseTargets.filter { it.rowIndex != target.parsed.rowIndex } } ?: emptyList(),
        dbExpenses = existingExpenses,
        onDismissRequest = { rowEditSheetOpen = false },
        onDismissFinished = { if (!rowEditSheetOpen) editingRowIndex = null },
        onSaveRow = { updatedRow ->
            rowToEdit?.let { target ->
                onPlanChange(TableImportPlanner.updateRow(plan, target.parsed.rowIndex) { updatedRow })
            }
            rowEditSheetOpen = false
        },
    )

    // Scheme A opening confirmation dialog
    CountGlassDialog(
        show = showOpeningDialog,
        title = "前移账户期初",
        summary = "部分账单早于账户期初，请确认更早的新期初日期与余额后一起导入。",
        onDismissRequest = { showOpeningDialog = false },
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            openingRequirements.forEach { req ->
                key(req.account.id) {
                    val acc = req.account
                    val curOpening = Instant.ofEpochMilli(acc.openingAt).atZone(ZoneId.systemDefault()).toLocalDate()
                    Text(
                        "${acc.name}（原期初 $curOpening，需不晚于 ${req.maxAllowedDate}）",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium,
                    )
                    DateTimePickerField(
                        value = openingDates[acc.id].orEmpty(),
                        label = "${acc.name}新期初日期",
                        includeTime = false,
                        onValueChange = { openingDates = openingDates + (acc.id to it) },
                    )
                    FormText(
                        state = openingBalances.getOrPut(acc.id) { TextFieldState() },
                        label = "${acc.name}新期初余额",
                        keyboard = KeyboardType.Decimal,
                    )
                }
            }
            openingError?.let {
                Text(it, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.footnote1)
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                CountDialogButton(
                    text = "取消",
                    onClick = { showOpeningDialog = false },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = "确认导入",
                    enabled = !working,
                    role = GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        try {
                            val confirmations = openingRequirements.associate { req ->
                                val acc = req.account
                                val dateText = openingDates[acc.id]?.trim().orEmpty()
                                val date = runCatching { LocalDate.parse(dateText) }.getOrNull()
                                    ?: throw IllegalArgumentException("请为「${acc.name}」填写有效日期（YYYY-MM-DD）")
                                val openingAt = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                require(openingAt < acc.openingAt && openingAt <= req.earliestOccurredAt) {
                                    "「${acc.name}」新期初日期须早于原期初且不晚于最早导入交易"
                                }
                                val balText = openingBalances[acc.id]?.text?.toString()?.trim().orEmpty()
                                require(balText.isNotEmpty()) { "请填写「${acc.name}」新期初余额" }
                                val balMinor = Money.parse(balText)
                                acc.id to OpeningConfirmation(acc.version, openingAt, balMinor)
                            }
                            showOpeningDialog = false
                            onCommit(plan, confirmations)
                        } catch (e: Exception) {
                            openingError = e.message ?: "请检查期初输入"
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PrecheckRowItem(
    row: PlannedImportRow,
    enabled: Boolean,
    onToggleSelect: () -> Unit,
    onEditRow: () -> Unit,
) {
    val effType = row.effectiveType()
    val title = row.merchant?.takeIf { it.isNotBlank() }
        ?: row.parsed.majorCategoryRaw?.takeIf { it.isNotBlank() }
        ?: typeName(effType)
    val badge = rowBadgeText(row)
    val fullTitle = if (badge != null) "$title · $badge" else title

    val timeStr = formatPreviewTime(row.parsed.occurredAt, row.parsed.utcOffsetMin, row.parsed.timePrecision)
    val accLabel = when (val a = row.accountResolution) {
        is AccountResolution.Existing -> a.accountName
        is AccountResolution.CreateNew -> "新建:${a.name}"
        AccountResolution.Unresolved -> row.parsed.accountRaw?.let { "待映射:$it" } ?: "未选账户"
    }
    val transferTargetLabel = if (effType == "TRANSFER") {
        when (val t = row.targetAccountResolution) {
            is AccountResolution.Existing -> " → ${t.accountName}"
            is AccountResolution.CreateNew -> " → 新建:${t.name}"
            AccountResolution.Unresolved -> row.parsed.targetAccountRaw?.let { " → 待映射:$it" } ?: " → 未选转入"
        }
    } else ""

    val catOrRefundLabel = when {
        row.isRefundRow() && row.refundMode == RefundHandlingMode.LINK_EXPENSE ->
            row.refundTarget?.let { "关联:${it.title}" } ?: "未关联原消费（入账后待分配）"
        row.isRefundRow() && row.refundMode == RefundHandlingMode.AS_INCOME ->
            (row.categoryResolution as? CategoryResolution.Existing)?.displayName ?: "普通收入"
        effType in setOf("EXPENSE", "INCOME") -> when (val c = row.categoryResolution) {
            is CategoryResolution.Existing -> c.displayName
            is CategoryResolution.CreateNew -> "新建:${c.parentName?.let { "$it/" }.orEmpty()}${c.name}"
            CategoryResolution.Uncategorized -> "待选分类"
        }
        else -> typeName(effType)
    }

    val summary = buildString {
        append("$timeStr · $accLabel$transferTargetLabel · $catOrRefundLabel")
        row.statusReason?.takeIf { it.isNotBlank() }?.let { reason ->
            if (!row.selected || row.kind != ImportRowKind.NORMAL) {
                append("\n$reason")
            }
        }
    }

    val amountText = if (row.kind == ImportRowKind.PARSE_ERROR) {
        "--"
    } else {
        val prefix = when (effType) {
            "EXPENSE" -> "−"
            "INCOME", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT" -> "+"
            "ADJUSTMENT" -> if (row.parsed.amountMinor > 0L) "+" else ""
            else -> ""
        }
        "$prefix${Money.formatDisplay(row.parsed.amountMinor)}"
    }

    BasicComponent(
        insideMargin = CountUiDefaults.RowPadding,
        enabled = enabled && !row.selectionLocked,
        startAction = {
            Checkbox(
                state = ToggleableState(row.selected),
                onClick = onToggleSelect,
                enabled = enabled && !row.selectionLocked,
            )
        },
        endActions = {
            val semanticAmountColor = transactionPrimaryAmountColor(effType)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    amountText,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        row.kind == ImportRowKind.PARSE_ERROR || !row.selected -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        semanticAmountColor != Color.Unspecified -> semanticAmountColor
                        else -> MiuixTheme.colorScheme.onSurface
                    },
                    textAlign = TextAlign.End,
                )
                if (!row.selectionLocked) FormChoiceChevron()
            }
        },
        onClick = { if (!row.selectionLocked) onEditRow() },
    ) {
        Text(
            fullTitle,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (row.selected) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            summary,
            style = MiuixTheme.textStyles.footnote1,
            color = if (needsAttention(row)) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun rowBadgeText(row: PlannedImportRow): String? = when {
    row.kind == ImportRowKind.DUPLICATE_TRASH -> "已在回收站"
    row.kind == ImportRowKind.DUPLICATE_EXISTING -> "已存在"
    row.kind == ImportRowKind.FAILED_CLOSED -> "失败/关闭"
    row.kind == ImportRowKind.PARSE_ERROR -> "解析失败"
    row.kind == ImportRowKind.CREDIT_CHANNEL -> "信用渠道"
    row.kind == ImportRowKind.NEUTRAL -> "中性"
    row.kind == ImportRowKind.SUSPECTED_DUPLICATE -> "疑似重复"
    row.isRefundRow() -> when (row.refundMode) {
        RefundHandlingMode.LINK_EXPENSE -> if (row.refundTarget != null) "退款·已关联" else "退款·待关联"
        RefundHandlingMode.AS_INCOME -> "退款·按收入"
        RefundHandlingMode.PENDING_REFUND -> "退款·待分配"
        RefundHandlingMode.SKIP -> "退款·跳过"
    }
    else -> null
}

private fun needsAttention(row: PlannedImportRow): Boolean {
    if (row.kind in setOf(ImportRowKind.CREDIT_CHANNEL, ImportRowKind.NEUTRAL, ImportRowKind.SUSPECTED_DUPLICATE, ImportRowKind.PARSE_ERROR)) {
        return true
    }
    if (row.selected && row.accountResolution == AccountResolution.Unresolved) return true
    if (row.selected && row.effectiveType() == "TRANSFER" && row.targetAccountResolution == AccountResolution.Unresolved) return true
    if (row.selected && row.isRefundRow() && row.refundMode == RefundHandlingMode.LINK_EXPENSE && row.refundTarget == null) return true
    return false
}

@Composable
private fun AccountMappingSheet(
    show: Boolean,
    entry: MissingAccountEntry?,
    allAccounts: List<Account>,
    existingMissingAccounts: Map<String, MissingAccountEntry>,
    amountsHidden: Boolean,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onApply: (AccountResolution) -> Unit,
) {
    val activeAccounts = remember(allAccounts) {
        allAccounts.filter { !it.archived && it.nature == "ASSET" }
    }
    val existingCfg = entry?.resolution as? AccountResolution.CreateNew
    val openingMaskedLocked = amountsHidden && existingCfg != null
    var mode by remember(entry?.rawName, show) {
        mutableStateOf(if (existingCfg != null) "CREATE" else "MAP")
    }
    val newNameField = remember(entry?.rawName, show) { TextFieldState(existingCfg?.name ?: entry?.rawName.orEmpty()) }
    val newName by newNameField
    var newType by remember(entry?.rawName, show) { mutableStateOf(existingCfg?.accountType ?: entry?.inferredType ?: "OTHER") }
    var newOpeningDate by remember(entry?.rawName, show) {
        mutableStateOf((existingCfg?.openingDate ?: entry?.earliestDate ?: LocalDate.now()).toString())
    }
    val newOpeningBalanceField = remember(entry?.rawName, show, openingMaskedLocked) {
        TextFieldState(if (openingMaskedLocked) "" else existingCfg?.let { Money.format(it.openingMinor) } ?: "0.00")
    }
    val newOpeningBalance by newOpeningBalanceField
    var localError by remember(entry?.rawName, show) { mutableStateOf<String?>(null) }

    CountGlassBottomSheet(
        show = show,
        title = entry?.let { "配置缺失账户：${it.rawName}" } ?: "配置缺失账户",
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        entry?.let { currentEntry ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassScrollableTabRow(
                    tabs = listOf("使用已有账户", "新建资产账户"),
                    selectedIndex = if (mode == "MAP") 0 else 1,
                    onSelect = { mode = if (it == 0) "MAP" else "CREATE" },
                    backdrop = null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (mode == "MAP") {
                    if (activeAccounts.isEmpty()) {
                        Text("没有可用账户，请选择「新建资产账户」。", style = MiuixTheme.textStyles.body2)
                    } else {
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                            activeAccounts.forEachIndexed { idx, acc ->
                                if (idx > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                val selected = (currentEntry.resolution as? AccountResolution.Existing)?.accountId == acc.id
                                BasicComponent(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = acc.name,
                                    endActions = if (selected) {
                                        { Icon(MiuixIcons.Symbol.Ok.toImageVector(), contentDescription = "已选择", tint = MiuixTheme.colorScheme.primary) }
                                    } else null,
                                    onClick = { onApply(AccountResolution.Existing(acc.id, acc.name)) },
                                )
                            }
                        }
                    }
                } else {
                    if (localError != null) OnTextChanged(newNameField) { localError = null }
                    FormText(newNameField, "新账户名称")
                    ChoiceField("资产类型", newType, importAssetTypeOptions) { newType = it; localError = null }
                    DateTimePickerField(newOpeningDate, "期初日期", includeTime = false) { newOpeningDate = it; localError = null }
                    if (openingMaskedLocked) {
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "期初余额",
                                summary = "****",
                            )
                        }
                        Text(
                            "余额已隐藏，已设置的期初余额将保持不变；如需修改请先在账户页显示金额。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    } else {
                        if (localError != null) OnTextChanged(newOpeningBalanceField) { localError = null }
                        FormText(newOpeningBalanceField, "期初余额", KeyboardType.Decimal)
                    }
                    localError?.let {
                        Text(it, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.footnote1)
                    }
                    Button(
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            try {
                                val trimmedName = newName.trim()
                                require(trimmedName.isNotEmpty()) { "请填写账户名称" }
                                require(!TableImportParsers.isCreditChannelHint(trimmedName)) {
                                    "账户名称不能使用花呗/信用卡等信用渠道名，请选择「映射到已有账户」"
                                }
                                val duplicateExisting = allAccounts.firstOrNull {
                                    it.name.trim().equals(trimmedName, ignoreCase = true)
                                }
                                if (duplicateExisting != null) {
                                    if (duplicateExisting.archived) {
                                        throw IllegalArgumentException("账户「$trimmedName」与已停用账户重名，请修改新账户名称或先恢复原停用账户")
                                    } else {
                                        throw IllegalArgumentException("账户「$trimmedName」已存在，请切换至「映射到已有账户」")
                                    }
                                }
                                val date = LocalDate.parse(newOpeningDate.trim())
                                require(!date.isAfter(currentEntry.earliestDate)) {
                                    "期初日期不能晚于该账户最早待导入交易日（${currentEntry.earliestDate}）"
                                }
                                val bal = if (amountsHidden && existingCfg != null) {
                                    existingCfg.openingMinor
                                } else {
                                    Money.parse(newOpeningBalance)
                                }
                                val conflictingCreateNew = existingMissingAccounts.entries.firstOrNull { (rawKey, otherEntry) ->
                                    val otherRes = otherEntry.resolution
                                    rawKey != currentEntry.rawName &&
                                        otherRes is AccountResolution.CreateNew &&
                                        otherRes.name.trim().equals(trimmedName, ignoreCase = true) &&
                                        (otherRes.accountType != newType || otherRes.openingDate != date || otherRes.openingMinor != bal)
                                }
                                require(conflictingCreateNew == null) {
                                    "已存在同名新建账户「$trimmedName」但类型或期初配置不同，请保持配置一致或更换名称"
                                }
                                onApply(AccountResolution.CreateNew(trimmedName, newType, date, bal))
                            } catch (e: Exception) {
                                localError = e.message ?: "请检查输入"
                            }
                        },
                    ) {
                        Text("确认新建设置")
                    }
                }
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CategoryMappingSheet(
    show: Boolean,
    entry: MissingCategoryEntry?,
    categories: List<Category>,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onApply: (CategoryResolution) -> Unit,
) {
    val direction = entry?.key?.direction ?: "EXPENSE"
    val sameDir = remember(categories, direction) {
        val selectableIds = MemoryRuleMatcher.buildSelectableCategoryIds(categories, direction)
        val byId = categories.associateBy { it.id }
        categories.filter { it.id in selectableIds }
            .map { cat ->
                val display = cat.parentId?.let { "${byId[it]?.name ?: ""} / ${cat.name}" } ?: cat.name
                cat to display
            }
    }
    var search by remember(entry?.key, show) { mutableStateOf("") }
    var searchExpanded by remember(entry?.key, show) { mutableStateOf(false) }

    CountGlassBottomSheet(
        show = show,
        title = entry?.let { "配置缺失分类：${it.key.displayPath}" } ?: "配置缺失分类",
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        entry?.let { currentEntry ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "导入时新建分类：${currentEntry.key.displayPath}",
                        summary = "保留一级/二级名称，按${if (currentEntry.key.direction == "INCOME") "收入" else "支出"}方向新建",
                        onClick = {
                            val res = if (currentEntry.key.minorName.isBlank()) {
                                CategoryResolution.CreateNew(currentEntry.key.direction, null, currentEntry.key.majorName)
                            } else {
                                CategoryResolution.CreateNew(currentEntry.key.direction, currentEntry.key.majorName, currentEntry.key.minorName)
                            }
                            onApply(res)
                        },
                    )
                }
                if (sameDir.isNotEmpty()) {
                    CountSearchBar(
                        query = search,
                        onQueryChange = { next ->
                            search = next
                            if (next.isNotEmpty() && !searchExpanded) searchExpanded = true
                        },
                        expanded = searchExpanded,
                        onExpandedChange = { searchExpanded = it },
                        inputModifier = Modifier.testTag("导入分类搜索"),
                        label = "搜索已有分类",
                    )
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        val filtered = sameDir.filter { search.isBlank() || it.second.contains(search, ignoreCase = true) }
                        items(filtered, key = { it.first.id }) { (cat, display) ->
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = display,
                                onClick = { onApply(CategoryResolution.Existing(cat.id, display)) },
                            )
                        }
                    }
                }
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RowEditSheet(
    show: Boolean,
    row: PlannedImportRow?,
    plan: ImportPlan,
    state: FoundationState,
    batchExpenses: List<RefundTarget.BatchRow>,
    dbExpenses: List<RefundTarget.ExistingExpense>,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onSaveRow: (PlannedImportRow) -> Unit,
) {
    val rowKey = row?.parsed?.rowIndex ?: -1
    var selected by remember(rowKey, show) { mutableStateOf(row?.selected ?: false) }
    var type by remember(rowKey, show) { mutableStateOf(row?.type ?: "EXPENSE") }
    var refundMode by remember(rowKey, show) { mutableStateOf(row?.refundMode ?: RefundHandlingMode.LINK_EXPENSE) }
    var accountRes by remember(rowKey, show) { mutableStateOf(row?.accountResolution ?: AccountResolution.Unresolved) }
    var targetAccountRes by remember(rowKey, show) { mutableStateOf(row?.targetAccountResolution ?: AccountResolution.Unresolved) }
    var categoryRes by remember(rowKey, show) { mutableStateOf(row?.categoryResolution ?: CategoryResolution.Uncategorized) }
    var refundTarget by remember(rowKey, show) { mutableStateOf(row?.refundTarget) }
    val merchantField = remember(rowKey, show) { TextFieldState(row?.merchant.orEmpty()) }
    val merchant by merchantField
    val noteField = remember(rowKey, show) { TextFieldState(row?.note.orEmpty()) }
    val note by noteField
    var selectionChanged by remember(rowKey, show) { mutableStateOf(false) }
    var targetChanged by remember(rowKey, show) { mutableStateOf(false) }

    var showRefundPicker by remember(rowKey, show) { mutableStateOf(false) }
    var refundQuery by remember(rowKey, show) { mutableStateOf("") }
    var refundSearchExpanded by remember(rowKey, show) { mutableStateOf(false) }

    val primaryIsCredit = row?.let { TableImportParsers.isCreditChannelHint(it.parsed.accountRaw) } ?: false
    val targetIsCredit = row?.let { TableImportParsers.isCreditChannelHint(it.parsed.targetAccountRaw) } ?: false

    val activeAccounts = remember(state.accounts) { state.accounts.filter { !it.archived && it.nature == "ASSET" } }
    val allNewAccountChoices = remember(plan.missingAccounts) {
        plan.missingAccounts.values
            .mapNotNull { it.resolution as? AccountResolution.CreateNew }
            .distinctBy { it.name.trim().lowercase() }
    }
    val primaryNewChoices = if (primaryIsCredit) emptyList() else allNewAccountChoices
    val targetNewChoices = if (targetIsCredit) emptyList() else allNewAccountChoices

    val primaryAccountChoices = remember(activeAccounts, primaryNewChoices) {
        activeAccounts.map { "E:${it.id}" to it.name } +
            primaryNewChoices.map { "N:${it.name}" to "新建：${it.name}" }
    }
    val targetAccountChoices = remember(activeAccounts, targetNewChoices) {
        activeAccounts.map { "E:${it.id}" to it.name } +
            targetNewChoices.map { "N:${it.name}" to "新建：${it.name}" }
    }
    val currentAccKey = when (val a = accountRes) {
        is AccountResolution.Existing -> "E:${a.accountId}"
        is AccountResolution.CreateNew -> "N:${a.name}"
        AccountResolution.Unresolved -> ""
    }
    val currentTargetAccKey = when (val t = targetAccountRes) {
        is AccountResolution.Existing -> "E:${t.accountId}"
        is AccountResolution.CreateNew -> "N:${t.name}"
        AccountResolution.Unresolved -> ""
    }

    fun parseAccChoice(key: String, newChoices: List<AccountResolution.CreateNew>): AccountResolution = when {
        key.startsWith("E:") -> {
            val id = key.removePrefix("E:").toLongOrNull()
            val acc = id?.let { targetId -> activeAccounts.firstOrNull { it.id == targetId } }
            if (acc != null) AccountResolution.Existing(acc.id, acc.name) else AccountResolution.Unresolved
        }
        key.startsWith("N:") -> {
            val name = key.removePrefix("N:")
            newChoices.firstOrNull { it.name == name } ?: AccountResolution.Unresolved
        }
        else -> AccountResolution.Unresolved
    }

    val isRefund = row?.isRefundRow() == true
    val effType = if (isRefund) {
        when (refundMode) {
            RefundHandlingMode.AS_INCOME -> "INCOME"
            RefundHandlingMode.LINK_EXPENSE, RefundHandlingMode.PENDING_REFUND -> "REFUND"
            RefundHandlingMode.SKIP -> type
        }
    } else {
        type
    }

    fun createNewCategoryKey(res: CategoryResolution.CreateNew): String =
        "N:${res.parentName.orEmpty()}\u0000${res.name}"

    val createNewCategories = remember(plan.missingCategories, categoryRes, effType) {
        if (effType !in setOf("EXPENSE", "INCOME")) {
            emptyList()
        } else {
            val fromPlan = plan.missingCategories.values
                .mapNotNull { it.resolution as? CategoryResolution.CreateNew }
                .filter { it.direction == effType }
            val currentNew = (categoryRes as? CategoryResolution.CreateNew)?.takeIf { it.direction == effType }
            (fromPlan + listOfNotNull(currentNew)).distinctBy {
                Triple(it.direction, it.parentName?.trim().orEmpty(), it.name.trim())
            }
        }
    }
    val categoryChoices = remember(state.categories, effType, createNewCategories, categoryRes) {
        val byId = state.categories.associateBy { it.id }
        val selectableIds = MemoryRuleMatcher.buildSelectableCategoryIds(state.categories, effType)
        val currentExistingId = (categoryRes as? CategoryResolution.Existing)?.categoryId
        val existingChoices = state.categories
            .filter {
                !it.archived && it.direction == effType &&
                    (it.id in selectableIds || it.id == currentExistingId)
            }
            .map { cat ->
                val display = cat.parentId?.let { "${byId[it]?.name ?: ""} / ${cat.name}" } ?: cat.name
                "E:${cat.id}" to display
            }
        val newChoices = createNewCategories.map { res ->
            val label = "新建：${res.parentName?.let { "$it / " }.orEmpty()}${res.name}"
            createNewCategoryKey(res) to label
        }
        existingChoices + newChoices
    }
    val currentCatKey = when (val c = categoryRes) {
        CategoryResolution.Uncategorized -> ""
        is CategoryResolution.Existing -> "E:${c.categoryId}"
        is CategoryResolution.CreateNew -> if (c.direction == effType) createNewCategoryKey(c) else ""
    }

    CountGlassBottomSheet(
        show = show,
        title = row?.let { "编辑第 ${it.parsed.sourceRowNumber} 行" } ?: "编辑账单",
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        row?.let { currentRow ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "勾选导入此笔账单",
                        endActions = {
                            Switch(
                                checked = selected,
                                onCheckedChange = { checked ->
                                    selected = checked
                                    selectionChanged = true
                                    if (currentRow.isRefundRow()) {
                                        if (!checked) {
                                            refundMode = RefundHandlingMode.SKIP
                                        } else if (refundMode == RefundHandlingMode.SKIP) {
                                            refundMode = if (plan.globalRefundMode != RefundHandlingMode.SKIP) {
                                                plan.globalRefundMode
                                            } else {
                                                RefundHandlingMode.LINK_EXPENSE
                                            }
                                        }
                                    }
                                },
                            )
                        },
                        onClick = {
                            selected = !selected
                            selectionChanged = true
                            if (currentRow.isRefundRow()) {
                                refundMode = if (selected) {
                                    if (refundMode == RefundHandlingMode.SKIP) {
                                        if (plan.globalRefundMode != RefundHandlingMode.SKIP) {
                                            plan.globalRefundMode
                                        } else {
                                            RefundHandlingMode.LINK_EXPENSE
                                        }
                                    } else {
                                        refundMode
                                    }
                                } else {
                                    RefundHandlingMode.SKIP
                                }
                            }
                        },
                    )
                }

                if (currentRow.isRefundRow()) {
                    ChoiceField(
                        label = "退款处理方式",
                        value = refundMode.name,
                        choices = RefundHandlingMode.entries.map { it.name to it.label },
                    ) { nextName ->
                        val nextMode = RefundHandlingMode.valueOf(nextName)
                        refundMode = nextMode
                        val nextSelected = nextMode != RefundHandlingMode.SKIP
                        if (nextSelected != selected || nextMode == RefundHandlingMode.SKIP) {
                            selectionChanged = true
                        }
                        selected = nextSelected
                    }
                    if (refundMode == RefundHandlingMode.LINK_EXPENSE) {
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "关联原消费",
                                summary = refundTarget?.let {
                                    "${it.title} · ${formatPreviewTime(it.occurredAt, it.utcOffsetMin, it.timePrecision)} · ${Money.formatDisplay(it.amountMinor)}"
                                } ?: "暂不关联（入账后进入待分配）",
                                endActions = { FormChoiceChevron() },
                                onClick = { showRefundPicker = true },
                            )
                        }
                    }
                } else {
                    ChoiceField(
                        label = "账单类型",
                        value = type,
                        choices = listOf(
                            "EXPENSE" to "支出",
                            "INCOME" to "收入",
                            "TRANSFER" to "转账",
                            "ADJUSTMENT" to "余额调整",
                            "REBATE" to "商品返利",
                            "REIMBURSEMENT" to "报销到账",
                            "AA_RECEIPT" to "AA 回款",
                        ),
                    ) { nextType ->
                        if (nextType != type) {
                            type = nextType
                            categoryRes = CategoryResolution.Uncategorized
                        }
                    }
                }

                ChoiceField(
                    label = if (effType == "TRANSFER") "转出账户" else "账户（仅资产账户）",
                    value = currentAccKey,
                    choices = primaryAccountChoices,
                ) { accountRes = parseAccChoice(it, primaryNewChoices) }

                if (effType == "TRANSFER") {
                    ChoiceField(
                        label = "转入账户",
                        value = currentTargetAccKey,
                        choices = targetAccountChoices,
                    ) { targetAccountRes = parseAccChoice(it, targetNewChoices) }
                }

                if (effType in setOf("EXPENSE", "INCOME")) {
                    ChoiceField(
                        label = "分类",
                        value = currentCatKey,
                        choices = categoryChoices,
                    ) { key ->
                        categoryRes = when {
                            key.startsWith("E:") -> {
                                val id = key.removePrefix("E:").toLongOrNull()
                                val matchedLabel = if (id != null) categoryChoices.firstOrNull { it.first == key }?.second else null
                                if (id == null || matchedLabel == null) CategoryResolution.Uncategorized
                                else CategoryResolution.Existing(id, matchedLabel)
                            }
                            key.startsWith("N:") -> {
                                createNewCategories.firstOrNull { createNewCategoryKey(it) == key }
                                    ?: CategoryResolution.Uncategorized
                            }
                            else -> CategoryResolution.Uncategorized
                        }
                    }
                }

                FormText(merchantField, "商户 / 交易对象")
                FormText(noteField, "备注")

                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onSaveRow(
                            currentRow.copy(
                                selected = selected,
                                type = type,
                                refundMode = refundMode,
                                accountResolution = accountRes,
                                targetAccountResolution = targetAccountRes,
                                categoryResolution = categoryRes,
                                refundTarget = refundTarget,
                                merchant = merchant.trim().takeIf { it.isNotEmpty() },
                                note = note.trim().takeIf { it.isNotEmpty() },
                                manualSelectionOverride = currentRow.manualSelectionOverride || selectionChanged,
                                manualRefundTargetOverride = currentRow.manualRefundTargetOverride || targetChanged,
                                selectedBeforeSkip = if (selectionChanged) null else currentRow.selectedBeforeSkip,
                            ),
                        )
                    },
                ) {
                    Text("保存修改")
                }
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    val allTargets: List<Pair<RefundTarget, String>> = remember(row, batchExpenses, dbExpenses) {
        if (row == null) emptyList()
        else {
            val recommended = row.refundCandidates.map { it.target to it.matchReason }
            val seenKeys = recommended.mapTo(HashSet()) { targetIdentityKey(it.first) }
            val extraBatch = batchExpenses
                .filter { targetIdentityKey(it) !in seenKeys }
                .map { it as RefundTarget to "本批待导入支出" }
            val extraDb = dbExpenses
                .filter { targetIdentityKey(it) !in seenKeys }
                .map { it as RefundTarget to "账本已有支出" }
            recommended + extraBatch + extraDb
        }
    }
    CountGlassBottomSheet(
        show = show && showRefundPicker && row != null,
        title = "选择退款关联的原消费",
        onDismissRequest = { showRefundPicker = false },
        onDismissFinished = {
            refundQuery = ""
            refundSearchExpanded = false
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CountSearchBar(
                query = refundQuery,
                onQueryChange = { next ->
                    refundQuery = next
                    if (next.isNotEmpty() && !refundSearchExpanded) refundSearchExpanded = true
                },
                expanded = refundSearchExpanded,
                onExpandedChange = { refundSearchExpanded = it },
                inputModifier = Modifier.testTag("导入退款搜索"),
                label = "搜索商户、金额或日期",
            )
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item(key = "none") {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "暂不关联",
                        summary = "作为未关联退款入账，稍后可在「待分配」关联",
                        onClick = {
                            refundTarget = null
                            targetChanged = true
                            showRefundPicker = false
                        },
                    )
                }
                val filtered = allTargets.filter { (t, hint) ->
                    if (refundQuery.isBlank()) true
                    else {
                        val q = refundQuery.trim()
                        t.title.contains(q, true) ||
                            hint.contains(q, true) ||
                            Money.format(t.amountMinor).contains(q) ||
                            formatPreviewTime(t.occurredAt, t.utcOffsetMin, t.timePrecision).contains(q, true)
                    }
                }
                items(filtered, key = { targetIdentityKey(it.first) }) { (t, hint) ->
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    val isSelected = refundTarget?.let { targetIdentityKey(it) == targetIdentityKey(t) } == true
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "${t.title} · ${Money.formatDisplay(t.amountMinor)}",
                        summary = "${formatPreviewTime(t.occurredAt, t.utcOffsetMin, t.timePrecision)} · $hint",
                        endActions = if (isSelected) {
                            { Icon(MiuixIcons.Symbol.Ok.toImageVector(), contentDescription = "已选择", tint = MiuixTheme.colorScheme.primary) }
                        } else null,
                        onClick = {
                            refundTarget = t
                            targetChanged = true
                            showRefundPicker = false
                        },
                    )
                }
            }
            TextButton(text = "取消", onClick = { showRefundPicker = false }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun YearMonthPickerSheet(
    show: Boolean,
    initialYear: Int,
    initialMonth: Int,
    onDismissRequest: () -> Unit,
    onConfirm: (Int, Int) -> Unit,
) {
    var year by rememberSaveable(show) { mutableIntStateOf(initialYear) }
    var month by rememberSaveable(show) { mutableIntStateOf(initialMonth) }
    CountGlassBottomSheet(
        show = show,
        title = "选择导出月份",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CountNumberPicker(
                    value = year,
                    onValueChange = { year = it },
                    accessibilityLabel = "年份",
                    modifier = Modifier.weight(1.2f),
                    range = 1900..2100,
                    label = { "${it}年" },
                )
                CountNumberPicker(
                    value = month,
                    onValueChange = { month = it },
                    accessibilityLabel = "月份",
                    modifier = Modifier.weight(1f),
                    range = 1..12,
                    wrapAround = true,
                    label = { String.format(Locale.ROOT, "%02d月", it) },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    onClick = { onConfirm(year, month) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("确定")
                }
            }
        }
    }
}

@Composable
private fun BusyBannerCard(message: String) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(CountUiDefaults.RowPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Text(message, style = MiuixTheme.textStyles.body2)
        }
    }
}

private fun describeAccountResolution(res: AccountResolution, hidden: Boolean): String = when (res) {
    AccountResolution.Unresolved -> "未配置（请点按选择映射或新建）"
    is AccountResolution.Existing -> "映射到已有账户：${res.accountName}"
    is AccountResolution.CreateNew -> {
        val typeLabel = importAssetTypeOptions.firstOrNull { it.first == res.accountType }?.second ?: res.accountType
        val balText = if (hidden) "****" else Money.formatDisplay(res.openingMinor)
        "导入时新建：$typeLabel · 期初 ${res.openingDate} ($balText)"
    }
}

private fun describeCategoryResolution(res: CategoryResolution): String = when (res) {
    CategoryResolution.Uncategorized -> "未配置（请点按选择映射或新建）"
    is CategoryResolution.Existing -> "映射到已有分类：${res.displayName}"
    is CategoryResolution.CreateNew -> "导入时新建：${res.parentName?.let { "$it / " }.orEmpty()}${res.name}"
}

private fun formatPreviewTime(epochMs: Long, utcOffsetMin: Int, precision: String): String {
    val dt = Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMin * 60))
    return dt.format(if (precision == "DAY") previewDateFormatter else previewTimeFormatter)
}

private fun targetIdentityKey(target: RefundTarget): String = when (target) {
    is RefundTarget.BatchRow -> "B:${target.rowIndex}"
    is RefundTarget.ExistingExpense -> "D:${target.transactionId}"
}

private fun resolveDocumentDisplayName(
    contentResolver: android.content.ContentResolver,
    uri: Uri,
): String? {
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)?.takeIf { it.isNotBlank() }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}
