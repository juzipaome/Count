package dev.count.ledger.automation

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.count.ledger.LedgerApplication
import dev.count.ledger.MainActivity
import dev.count.ledger.R
import dev.count.ledger.data.IngestResult
import dev.count.ledger.data.OverlayQuickOptions
import dev.count.ledger.data.QuickConfirmResult
import dev.count.ledger.data.QuickSelectOption
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AutomationOverlayController(private val appContext: Context) {
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val actionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var attachedBinding: OverlaySheetBinding? = null
    private var showRequestToken = 0L
    private var pendingTaskId: String? = null
    private var pendingLedgerInstanceId: String? = null
    private var pendingAlert: AutomationDraftAlert? = null
    private var pendingAlertUpdated: Boolean = false

    fun showDraftPopup(draft: IngestResult.CreatedDraft) {
        showDraftPopup(draft.toAlert(), isUpdate = false)
    }

    fun showDraftPopup(
        alert: AutomationDraftAlert,
        isUpdate: Boolean = false,
        dbGeneration: Long = -1L,
        ledgerInstanceId: String? = null,
    ) {
        mainHandler.post {
            if (!canDrawOverlays(appContext)) return@post
            val app = appContext as? LedgerApplication
            if (app?.isRestoreInProgress == true) return@post
            val effectiveGen = if (dbGeneration >= 0L) dbGeneration else app?.databaseGeneration?.value ?: 0L
            val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: app?.currentLedgerInstanceId
            if (app != null && app.databaseGeneration.value != effectiveGen) return@post
            if (app != null && effectiveLedgerId != null && app.currentLedgerInstanceId != effectiveLedgerId) return@post
            val existing = attachedBinding
            if (isUpdate) {
                if (pendingTaskId == alert.taskId &&
                    pendingLedgerInstanceId == effectiveLedgerId &&
                    (app == null || app.databaseGeneration.value == effectiveGen)
                ) {
                    pendingAlert = alert
                    pendingAlertUpdated = true
                    if (existing == null || existing.taskId != alert.taskId) {
                        return@post
                    }
                }
                if (existing == null) return@post
                if (existing.taskId != alert.taskId ||
                    existing.dbGeneration != effectiveGen ||
                    (effectiveLedgerId != null && existing.ledgerInstanceId != effectiveLedgerId)
                ) {
                    return@post
                }
                if (!existing.isDismissing && !existing.isConfirming) {
                    updateDraftContent(
                        binding = existing,
                        alert = alert,
                        allowMatchedAccountSync = !existing.accountTouched,
                    )
                }
                return@post
            }

            val token = ++showRequestToken
            pendingTaskId = alert.taskId
            pendingLedgerInstanceId = effectiveLedgerId
            pendingAlert = alert
            pendingAlertUpdated = false
            if (app == null) {
                pendingTaskId = null
                pendingLedgerInstanceId = null
                pendingAlert = null
                pendingAlertUpdated = false
                showLoadedSheet(alert, options = null, dbGeneration = effectiveGen, ledgerInstanceId = effectiveLedgerId)
                return@post
            }
            actionScope.launch {
                if (!app.writeGate.tryEnterWrite()) return@launch
                val options = try {
                    if (app.databaseGeneration.value != effectiveGen ||
                        (effectiveLedgerId != null && app.currentLedgerInstanceId != effectiveLedgerId)
                    ) {
                        return@launch
                    }
                    runCatching {
                        app.repository.recognition.loadOverlayQuickOptions(alert.taskId)
                    }.getOrNull()
                } finally {
                    app.writeGate.exitWrite()
                }
                mainHandler.post {
                    if (showRequestToken != token || !canDrawOverlays(appContext)) return@post
                    if (app.isRestoreInProgress ||
                        app.databaseGeneration.value != effectiveGen ||
                        (effectiveLedgerId != null && app.currentLedgerInstanceId != effectiveLedgerId)
                    ) {
                        pendingTaskId = null
                        pendingLedgerInstanceId = null
                        pendingAlert = null
                        pendingAlertUpdated = false
                        return@post
                    }
                    val latestAlert = pendingAlert?.takeIf { it.taskId == alert.taskId } ?: alert
                    val preferAlertAccount = pendingAlertUpdated && pendingAlert?.taskId == alert.taskId
                    pendingTaskId = null
                    pendingLedgerInstanceId = null
                    pendingAlert = null
                    pendingAlertUpdated = false
                    if (options == null) return@post
                    showLoadedSheet(
                        alert = latestAlert,
                        options = options,
                        dbGeneration = effectiveGen,
                        ledgerInstanceId = effectiveLedgerId,
                        preferAlertAccount = preferAlertAccount,
                    )
                }
            }
        }
    }

    private fun showLoadedSheet(
        alert: AutomationDraftAlert,
        options: OverlayQuickOptions?,
        dbGeneration: Long,
        ledgerInstanceId: String?,
        preferAlertAccount: Boolean = false,
    ) {
        dismissImmediateInternal()

        val palette = resolvePalette()
        val screenWidthPx = runCatching { windowManager.currentWindowMetrics.bounds.width() }
            .getOrElse { appContext.resources.displayMetrics.widthPixels }
        val sheetWidthParam = if (screenWidthPx <= dp(480)) {
            FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            dp(480)
        }
        val initialNavBottom = resolveNavigationBarBottomPx()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            fitInsetsTypes = 0
        }

        lateinit var binding: OverlaySheetBinding
        val modalRoot = OverlayModalRoot(
            context = appContext,
            onBackPressed = {
                if (!binding.isDismissing && !binding.isConfirming) {
                    dismissAnimatedInternal(binding)
                }
            },
        ).apply {
            clipChildren = false
            clipToPadding = false
        }

        val scrimView = View(appContext).apply {
            setBackgroundColor(palette.scrimColor)
            setOnClickListener {
                if (!binding.isDismissing && !binding.isConfirming) {
                    dismissAnimatedInternal(binding)
                }
            }
        }

        val topCornerRadius = dpFloat(28f)
        val sheetLayout = OverlayBottomSheetLayout(
            context = appContext,
            onDragProgress = { progress ->
                if (!binding.isDismissing && attachedBinding === binding) {
                    scrimView.alpha = progress
                }
            },
            onSnapBack = {
                animateSnapBack(binding)
            },
            onSwipeDismiss = {
                if (!binding.isConfirming) {
                    dismissAnimatedInternal(binding)
                } else {
                    animateSnapBack(binding)
                }
            },
        ).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(20), dp(12), dp(20), initialNavBottom + dp(18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    topCornerRadius, topCornerRadius,
                    topCornerRadius, topCornerRadius,
                    0f, 0f,
                    0f, 0f,
                )
                setColor(palette.sheetBg)
            }
            elevation = dpFloat(20f)
            outlineAmbientShadowColor = palette.shadowColor
            outlineSpotShadowColor = palette.shadowColor
        }

        modalRoot.setOnApplyWindowInsetsListener { view, insets ->
            val navBottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            val targetBottomPadding = navBottom + dp(18)
            if (sheetLayout.paddingBottom != targetBottomPadding) {
                sheetLayout.setPadding(dp(20), dp(12), dp(20), targetBottomPadding)
            }
            view.onApplyWindowInsets(insets)
        }

        val grabberView = View(appContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(2f)
                setColor(palette.grabberColor)
            }
        }

        val iconView = ImageView(appContext).apply {
            setImageResource(R.drawable.ic_ledger)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val titleView = TextView(appContext).apply {
            setTextColor(palette.primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dpFloat(2f), 1f)
        }
        val subtitleView = TextView(appContext).apply {
            setTextColor(palette.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val textColumn = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                titleView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                subtitleView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) },
            )
        }

        val amountView = TextView(appContext).apply {
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            maxLines = 1
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        val headerRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = roundedRippleDrawable(
                radiusPx = dpFloat(16f),
                fillColor = 0x00000000,
                rippleColor = palette.cardRipple,
            )
            addView(iconView, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(
                textColumn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                },
            )
            addView(
                amountView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val accountOptions = options?.accounts.orEmpty()
        val showAccountRow = accountOptions.isNotEmpty()
        val showCategoryRow = options?.showCategories == true
        val showSettlementRow = options?.showSettlementOptions == true
        val hasAnySelector = showAccountRow || showCategoryRow || showSettlementRow

        val accountChips = ArrayList<Pair<Long, TextView>>(accountOptions.size)
        var accountScrollView: HorizontalScrollView? = null
        val accountSelectorRow = if (showAccountRow) {
            buildChipSelectorRow(
                label = "账户",
                palette = palette,
                onScrollCreated = { accountScrollView = it },
            ) { chipContainer ->
                accountOptions.forEachIndexed { index, opt ->
                    val chip = createChoiceChip(
                        text = opt.label,
                        isLast = index == accountOptions.lastIndex,
                        chipContainer = chipContainer,
                    )
                    chip.setOnClickListener {
                        if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
                        binding.selectedAccountId = opt.id
                        binding.accountTouched = true
                        binding.accountSuggestedByMemory = false
                        refreshAccountChips(binding)
                        refreshPrimaryButton(binding)
                    }
                    accountChips += opt.id to chip
                }
            }
        } else null

        val categoryOptions: List<QuickSelectOption> = if (showCategoryRow) {
            options.categories
        } else emptyList()
        val categoryChips = ArrayList<Pair<Long?, TextView>>(categoryOptions.size)
        var categoryScrollView: HorizontalScrollView? = null
        val categorySelectorRow = if (showCategoryRow) {
            buildChipSelectorRow(
                label = "分类",
                palette = palette,
                onScrollCreated = { categoryScrollView = it },
            ) { chipContainer ->
                categoryOptions.forEachIndexed { index, opt ->
                    val chip = createChoiceChip(
                        text = opt.label,
                        isLast = index == categoryOptions.lastIndex,
                        chipContainer = chipContainer,
                    )
                    val categoryId = opt.id
                    chip.setOnClickListener {
                        if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
                        binding.selectedCategoryId = categoryId
                        binding.categoryTouched = true
                        refreshCategoryChips(binding)
                        if (!binding.accountTouched &&
                            (binding.selectedAccountId == null || binding.accountSuggestedByMemory)
                        ) {
                            val preferredAccountId = binding.categoryPreferredAccountIds[categoryId]
                            if (preferredAccountId != null && binding.accountChips.any { it.first == preferredAccountId }) {
                                binding.selectedAccountId = preferredAccountId
                                binding.accountSuggestedByMemory = true
                                refreshAccountChips(binding)
                                binding.accountScroll?.let { sv ->
                                    scrollChipIntoView(sv, binding.accountChips.firstOrNull { it.first == preferredAccountId }?.second)
                                }
                            }
                        }
                        refreshPrimaryButton(binding)
                    }
                    categoryChips += categoryId to chip
                }
            }
        } else null

        var reimbursementChip: TextView? = null
        var aaChip: TextView? = null
        val settlementSelectorRow = if (showSettlementRow) {
            buildChipSelectorRow(
                label = "结算",
                palette = palette,
                onScrollCreated = {},
            ) { chipContainer ->
                val reim = createChoiceChip(
                    text = "待报销",
                    isLast = false,
                    chipContainer = chipContainer,
                )
                reim.setOnClickListener {
                    if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
                    binding.markReimbursement = !binding.markReimbursement
                    binding.reimbursementTouched = true
                    refreshSettlementChips(binding)
                }
                reimbursementChip = reim
                val aa = createChoiceChip(
                    text = "待 AA",
                    isLast = true,
                    chipContainer = chipContainer,
                )
                aa.setOnClickListener {
                    if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
                    binding.markAa = !binding.markAa
                    binding.aaTouched = true
                    refreshSettlementChips(binding)
                }
                aaChip = aa
            }
        } else null

        val actionsRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val laterBtn = TextView(appContext).apply {
            text = "忽略"
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setTextColor(palette.mutedButtonText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedRippleDrawable(
                radiusPx = dpFloat(16f),
                fillColor = palette.mutedButtonBg,
                rippleColor = palette.mutedRipple,
            )
        }
        val spacer = View(appContext)
        val primaryBtn = TextView(appContext).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setTextColor(palette.primaryButtonText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedRippleDrawable(
                radiusPx = dpFloat(16f),
                fillColor = palette.primaryButtonBg,
                rippleColor = palette.primaryRipple,
            )
        }
        actionsRow.addView(laterBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actionsRow.addView(spacer, LinearLayout.LayoutParams(dp(12), 1))
        actionsRow.addView(primaryBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.55f))

        sheetLayout.addView(
            grabberView,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            },
        )
        sheetLayout.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        if (hasAnySelector) {
            val dividerView = View(appContext).apply {
                setBackgroundColor(palette.dividerColor)
            }
            sheetLayout.addView(
                dividerView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(12)
                },
            )
            if (accountSelectorRow != null) {
                sheetLayout.addView(
                    accountSelectorRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            if (categorySelectorRow != null) {
                sheetLayout.addView(
                    categorySelectorRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (accountSelectorRow != null) topMargin = dp(10)
                    },
                )
            }
            if (settlementSelectorRow != null) {
                sheetLayout.addView(
                    settlementSelectorRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (accountSelectorRow != null || categorySelectorRow != null) topMargin = dp(10)
                    },
                )
            }
        }
        sheetLayout.addView(
            actionsRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) },
        )

        modalRoot.addView(
            scrimView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        modalRoot.addView(
            sheetLayout,
            FrameLayout.LayoutParams(sheetWidthParam, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = 0
            },
        )

        val alertMatchedInOptions = alert.matchedAccountId?.takeIf { id -> accountOptions.any { it.id == id } }
        val initialAccountId = when {
            options == null -> alert.matchedAccountId
            preferAlertAccount -> alertMatchedInOptions
            options.selectedAccountId != null -> options.selectedAccountId
            else -> alertMatchedInOptions
        }
        val initialAccountSuggestedByMemory = when {
            preferAlertAccount -> alert.accountSuggestedByMemory
            else -> options?.accountSuggestedByMemory ?: alert.accountSuggestedByMemory
        }

        binding = OverlaySheetBinding(
            taskId = alert.taskId,
            dbGeneration = dbGeneration,
            ledgerInstanceId = ledgerInstanceId,
            alert = alert,
            modalRoot = modalRoot,
            scrimView = scrimView,
            sheetLayout = sheetLayout,
            palette = palette,
            headerRow = headerRow,
            titleView = titleView,
            subtitleView = subtitleView,
            amountView = amountView,
            laterBtn = laterBtn,
            primaryBtn = primaryBtn,
            accountScroll = accountScrollView,
            categoryScroll = categoryScrollView,
            accountChips = accountChips,
            categoryChips = categoryChips,
            reimbursementChip = reimbursementChip,
            aaChip = aaChip,
            hasActiveAccountLookup = options != null,
            selectedAccountId = initialAccountId,
            selectedCategoryId = options?.selectedCategoryId,
            markReimbursement = options?.markReimbursement == true,
            markAa = options?.markAa == true,
            accountSuggestedByMemory = initialAccountSuggestedByMemory,
            categoryPreferredAccountIds = options?.categoryPreferredAccountIds.orEmpty(),
        )

        updateDraftContent(binding, alert, allowMatchedAccountSync = false)
        refreshAccountChips(binding)
        refreshCategoryChips(binding)
        refreshSettlementChips(binding)
        refreshPrimaryButton(binding)

        runCatching {
            windowManager.addView(modalRoot, params)
            attachedBinding = binding
            modalRoot.requestFocus()
            modalRoot.post {
                if (attachedBinding === binding && !binding.isDismissing) {
                    modalRoot.requestFocus()
                    accountScrollView?.let { sv ->
                        scrollChipIntoView(sv, accountChips.firstOrNull { it.first == binding.selectedAccountId }?.second)
                    }
                    categoryScrollView?.let { sv ->
                        scrollChipIntoView(sv, categoryChips.firstOrNull { it.first == binding.selectedCategoryId }?.second)
                    }
                }
            }
            playEnterAnimation(binding)
        }
    }

    private inline fun buildChipSelectorRow(
        label: String,
        palette: OverlayPalette,
        crossinline onScrollCreated: (HorizontalScrollView) -> Unit,
        populateChips: (LinearLayout) -> Unit,
    ): LinearLayout {
        val row = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val labelView = TextView(appContext).apply {
            text = label
            setTextColor(palette.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        val chipContainer = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        populateChips(chipContainer)
        val scrollView = HorizontalScrollView(appContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(
                chipContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        onScrollCreated(scrollView)
        row.addView(
            labelView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(10) },
        )
        row.addView(
            scrollView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        return row
    }

    private fun createChoiceChip(
        text: String,
        isLast: Boolean,
        chipContainer: LinearLayout,
    ): TextView {
        val chip = TextView(appContext).apply {
            this.text = text
            gravity = Gravity.CENTER
            minHeight = dp(32)
            maxWidth = dp(180)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        chipContainer.addView(
            chip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (!isLast) marginEnd = dp(8)
            },
        )
        return chip
    }

    private fun refreshAccountChips(binding: OverlaySheetBinding) {
        val selectedId = binding.selectedAccountId
        binding.accountChips.forEach { (id, view) ->
            applyChipStyle(view, selected = id == selectedId, palette = binding.palette)
        }
    }

    private fun refreshCategoryChips(binding: OverlaySheetBinding) {
        val selectedId = binding.selectedCategoryId
        binding.categoryChips.forEach { (id, view) ->
            applyChipStyle(view, selected = id == selectedId, palette = binding.palette)
        }
    }

    private fun refreshSettlementChips(binding: OverlaySheetBinding) {
        binding.reimbursementChip?.let { view ->
            view.isSelected = binding.markReimbursement
            view.contentDescription = if (binding.markReimbursement) "待报销，已选中" else "待报销，未选中"
            applyChipStyle(view, selected = binding.markReimbursement, palette = binding.palette)
        }
        binding.aaChip?.let { view ->
            view.isSelected = binding.markAa
            view.contentDescription = if (binding.markAa) "待 AA，已选中" else "待 AA，未选中"
            applyChipStyle(view, selected = binding.markAa, palette = binding.palette)
        }
    }

    private fun applyChipStyle(view: TextView, selected: Boolean, palette: OverlayPalette) {
        if (selected) {
            view.setTextColor(palette.chipSelectedText)
            view.typeface = Typeface.DEFAULT_BOLD
            view.background = roundedRippleDrawable(
                radiusPx = dpFloat(12f),
                fillColor = palette.chipSelectedBg,
                rippleColor = palette.cardRipple,
                strokePx = dp(1),
                strokeColor = palette.chipSelectedStroke,
            )
        } else {
            view.setTextColor(palette.chipUnselectedText)
            view.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            view.background = roundedRippleDrawable(
                radiusPx = dpFloat(12f),
                fillColor = palette.chipUnselectedBg,
                rippleColor = palette.cardRipple,
            )
        }
        view.setPadding(dp(12), dp(6), dp(12), dp(6))
    }

    private fun scrollChipIntoView(scrollView: HorizontalScrollView, chip: View?) {
        chip ?: return
        val targetX = (chip.left - (scrollView.width - chip.width) / 2).coerceAtLeast(0)
        scrollView.scrollTo(targetX, 0)
    }

    private fun canQuickConfirmNow(binding: OverlaySheetBinding): Boolean {
        return if (binding.hasActiveAccountLookup) {
            binding.alert.canQuickConfirmWith(binding.selectedAccountId, binding.selectedCategoryId) &&
                binding.accountChips.any { it.first == binding.selectedAccountId }
        } else {
            binding.alert.canQuickConfirmWith(binding.alert.matchedAccountId, binding.selectedCategoryId)
        }
    }

    private fun refreshPrimaryButton(binding: OverlaySheetBinding) {
        if (binding.isConfirming) return
        binding.laterBtn.text = if (binding.alert.isSuspectedDuplicate) "是同一笔" else "忽略"
        binding.primaryBtn.apply {
            isEnabled = true
            alpha = 1f
            text = when {
                binding.alert.isSuspectedDuplicate -> "去核对"
                canQuickConfirmNow(binding) -> "直接入账"
                else -> "去核对入账"
            }
        }
    }

    private fun updateDraftContent(
        binding: OverlaySheetBinding,
        alert: AutomationDraftAlert,
        allowMatchedAccountSync: Boolean,
    ) {
        val previousAlert = binding.alert
        val wasQuickConfirmable = canQuickConfirmNow(binding)
        binding.alert = alert
        if (allowMatchedAccountSync && alert.matchedAccountId != null) {
            if (binding.accountChips.any { it.first == alert.matchedAccountId }) {
                binding.selectedAccountId = alert.matchedAccountId
                binding.accountSuggestedByMemory = alert.accountSuggestedByMemory
                refreshAccountChips(binding)
                binding.accountScroll?.let { sv ->
                    scrollChipIntoView(sv, binding.accountChips.firstOrNull { it.first == alert.matchedAccountId }?.second)
                }
            }
        }
        if (!binding.categoryTouched && alert.matchedCategoryId != null) {
            if (binding.categoryChips.any { it.first == alert.matchedCategoryId }) {
                binding.selectedCategoryId = alert.matchedCategoryId
                refreshCategoryChips(binding)
                binding.categoryScroll?.let { sv ->
                    scrollChipIntoView(sv, binding.categoryChips.firstOrNull { it.first == alert.matchedCategoryId }?.second)
                }
            }
        }
        val isQuickConfirmableNow = canQuickConfirmNow(binding)
        if (previousAlert.confirmationFields() != alert.confirmationFields() ||
            (!wasQuickConfirmable && isQuickConfirmableNow)
        ) {
            binding.quickConfirmGuardUntilMs = android.os.SystemClock.elapsedRealtime() + 500L
        }
        val role = alert.amountSemanticRole()
        binding.titleView.text = alert.overlayPrimaryTitle()
        binding.titleView.setTextColor(binding.palette.primaryText)
        binding.subtitleView.text = alert.overlayHeaderHint()
        binding.amountView.text = alert.signedAmountText()
        binding.amountView.setTextColor(binding.palette.amountColor(role))
        binding.amountView.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (role == AlertAmountRole.NEEDS_REVIEW) 15f else 20f,
        )

        binding.headerRow.setOnClickListener {
            if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
            openReviewSavingSelections(binding)
        }
        binding.laterBtn.setOnClickListener {
            if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
            if (binding.alert.isSuspectedDuplicate) {
                performResolveSameDraft(binding)
            } else {
                performIgnoreDraft(binding)
            }
        }
        binding.primaryBtn.setOnClickListener {
            if (binding.isDismissing || binding.isConfirming) return@setOnClickListener
            if (!canQuickConfirmNow(binding) ||
                android.os.SystemClock.elapsedRealtime() < binding.quickConfirmGuardUntilMs
            ) {
                openReviewSavingSelections(binding)
            } else {
                binding.isConfirming = true
                binding.primaryBtn.isEnabled = false
                binding.primaryBtn.alpha = 0.72f
                binding.laterBtn.isEnabled = false
                binding.laterBtn.alpha = 0.5f
                binding.primaryBtn.text = "入账中…"
                performQuickConfirm(binding)
            }
        }
        refreshPrimaryButton(binding)
    }

    private fun openReviewSavingSelections(binding: OverlaySheetBinding) {
        val taskId = binding.taskId
        val expectedDbGen = binding.dbGeneration
        val expectedLedgerId = binding.ledgerInstanceId
        val saveAccount = binding.accountTouched || (binding.accountSuggestedByMemory && binding.selectedAccountId != null)
        val markAccountEdited = binding.accountTouched
        val saveCategory = binding.categoryTouched
        val saveReimbursement = binding.reimbursementTouched
        val saveAa = binding.aaTouched
        val selectedAccount = binding.selectedAccountId
        val selectedCategory = binding.selectedCategoryId
        val markReimbursement = binding.markReimbursement
        val markAa = binding.markAa
        dismissAnimatedInternal(binding)
        val app = appContext as? LedgerApplication
        if (app == null) {
            openDraftReview(taskId, expectedLedgerId)
            return
        }
        if (app.isRestoreInProgress ||
            app.databaseGeneration.value != expectedDbGen ||
            (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
        ) {
            return
        }
        if (!saveAccount && !saveCategory && !saveReimbursement && !saveAa) {
            openDraftReview(taskId, expectedLedgerId)
            return
        }
        actionScope.launch {
            if (!app.writeGate.tryEnterWrite()) {
                return@launch
            }
            var generationStillValid = false
            try {
                if (app.databaseGeneration.value == expectedDbGen &&
                    (expectedLedgerId == null || app.currentLedgerInstanceId == expectedLedgerId)
                ) {
                    generationStillValid = true
                    runCatching {
                        app.repository.recognition.saveOverlayQuickSelection(
                            taskId = taskId,
                            accountId = selectedAccount,
                            categoryId = selectedCategory,
                            applyAccount = saveAccount,
                            applyCategory = saveCategory,
                            markReimbursement = markReimbursement,
                            markAa = markAa,
                            applyReimbursement = saveReimbursement,
                            applyAa = saveAa,
                            markAccountEdited = markAccountEdited,
                        )
                    }
                }
            } finally {
                app.writeGate.exitWrite()
            }
            if (generationStillValid) {
                mainHandler.post {
                    if (app.databaseGeneration.value == expectedDbGen &&
                        (expectedLedgerId == null || app.currentLedgerInstanceId == expectedLedgerId) &&
                        !app.isRestoreInProgress
                    ) {
                        openDraftReview(taskId, expectedLedgerId)
                    }
                }
            }
        }
    }

    private fun performIgnoreDraft(binding: OverlaySheetBinding) {
        val taskId = binding.taskId
        val expectedDbGen = binding.dbGeneration
        val expectedLedgerId = binding.ledgerInstanceId
        dismissAnimatedInternal(binding)
        AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
        val app = appContext as? LedgerApplication ?: return
        if (app.isRestoreInProgress ||
            app.databaseGeneration.value != expectedDbGen ||
            (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
        ) {
            return
        }
        actionScope.launch {
            if (!app.writeGate.tryEnterWrite()) {
                return@launch
            }
            try {
                if (app.databaseGeneration.value == expectedDbGen &&
                    (expectedLedgerId == null || app.currentLedgerInstanceId == expectedLedgerId)
                ) {
                    runCatching { app.repository.recognition.dismissDraftIfPending(taskId) }
                }
            } finally {
                app.writeGate.exitWrite()
            }
        }
    }

    private fun performResolveSameDraft(binding: OverlaySheetBinding) {
        val taskId = binding.taskId
        val expectedDbGen = binding.dbGeneration
        val expectedLedgerId = binding.ledgerInstanceId
        dismissAnimatedInternal(binding)
        AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
        val app = appContext as? LedgerApplication ?: return
        if (app.isRestoreInProgress ||
            app.databaseGeneration.value != expectedDbGen ||
            (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
        ) {
            return
        }
        actionScope.launch {
            if (!app.writeGate.tryEnterWrite()) {
                return@launch
            }
            try {
                if (app.databaseGeneration.value == expectedDbGen &&
                    (expectedLedgerId == null || app.currentLedgerInstanceId == expectedLedgerId)
                ) {
                    runCatching { app.repository.recognition.resolveSuspectedDuplicateAsSame(taskId) }
                }
            } finally {
                app.writeGate.exitWrite()
            }
        }
    }

    private fun performQuickConfirm(binding: OverlaySheetBinding) {
        val app = appContext as? LedgerApplication
        if (app == null) {
            dismissImmediateInternal()
            openDraftReview(binding.taskId, binding.ledgerInstanceId)
            return
        }
        val expectedDbGen = binding.dbGeneration
        val expectedLedgerId = binding.ledgerInstanceId
        if (app.isRestoreInProgress ||
            app.databaseGeneration.value != expectedDbGen ||
            (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
        ) {
            binding.isConfirming = false
            dismissImmediateInternal()
            return
        }
        val taskId = binding.taskId
        val expectedFields = binding.alert.confirmationFields()
        val accountTouched = binding.accountTouched
        val overrideAccountId = if (accountTouched || binding.accountSuggestedByMemory) {
            binding.selectedAccountId
        } else {
            null
        }
        val overrideCategoryId = binding.selectedCategoryId
        val hasCategoryOverride = binding.categoryTouched
        val overrideMarkReimbursement = if (binding.reimbursementTouched) binding.markReimbursement else null
        val overrideMarkAa = if (binding.aaTouched) binding.markAa else null
        actionScope.launch {
            if (!app.writeGate.tryEnterWrite()) {
                mainHandler.post {
                    if (attachedBinding === binding && !binding.isDismissing) {
                        binding.isConfirming = false
                        dismissImmediateInternal()
                    }
                }
                return@launch
            }
            var generationMismatch = false
            val result = try {
                if (app.databaseGeneration.value != expectedDbGen ||
                    (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
                ) {
                    generationMismatch = true
                    null
                } else {
                    runCatching {
                        app.repository.recognition.quickConfirmDraft(
                            taskId = taskId,
                            overrideAccountId = overrideAccountId,
                            overrideCategoryId = overrideCategoryId,
                            hasCategoryOverride = hasCategoryOverride,
                            overrideMarkReimbursement = overrideMarkReimbursement,
                            overrideMarkAa = overrideMarkAa,
                            overrideAccountEdited = accountTouched,
                            expectedFields = expectedFields,
                        )
                    }.getOrNull()
                }
            } finally {
                app.writeGate.exitWrite()
            }
            mainHandler.post {
                if (generationMismatch ||
                    app.databaseGeneration.value != expectedDbGen ||
                    (expectedLedgerId != null && app.currentLedgerInstanceId != expectedLedgerId)
                ) {
                    if (attachedBinding === binding) {
                        binding.isConfirming = false
                        dismissImmediateInternal()
                    }
                    return@post
                }
                if (attachedBinding !== binding || binding.taskId != taskId || binding.isDismissing) {
                    if (result is QuickConfirmResult.NeedsReview && !app.isRestoreInProgress) {
                        openDraftReview(taskId, expectedLedgerId)
                    }
                    return@post
                }
                binding.isConfirming = false
                when (result) {
                    is QuickConfirmResult.Saved -> {
                        dismissAnimatedInternal(binding)
                        val suffix = formatSettlementToastSuffix(result.markReimbursement, result.markAa)
                        Toast.makeText(appContext, result.alert.savedFocusTitle() + suffix, Toast.LENGTH_SHORT).show()
                    }
                    is QuickConfirmResult.AlreadySaved -> {
                        dismissAnimatedInternal(binding)
                        val suffix = formatSettlementToastSuffix(result.markReimbursement, result.markAa)
                        Toast.makeText(appContext, result.alert.savedFocusTitle() + suffix, Toast.LENGTH_SHORT).show()
                    }
                    is QuickConfirmResult.NeedsReview, null -> {
                        dismissImmediateInternal()
                        openDraftReview(taskId, expectedLedgerId)
                    }
                    is QuickConfirmResult.Ignored -> dismissAnimatedInternal(binding)
                }
            }
        }
    }

    private fun formatSettlementToastSuffix(markReimbursement: Boolean, markAa: Boolean): String = when {
        markReimbursement && markAa -> "（待报销、待 AA）"
        markReimbursement -> "（待报销）"
        markAa -> "（待 AA）"
        else -> ""
    }

    fun dismissIfTask(taskId: String, ledgerInstanceId: String? = null) {
        val action = {
            if (pendingTaskId == taskId &&
                (ledgerInstanceId == null || pendingLedgerInstanceId == ledgerInstanceId)
            ) {
                showRequestToken++
                pendingTaskId = null
                pendingLedgerInstanceId = null
                pendingAlert = null
                pendingAlertUpdated = false
            }
            val current = attachedBinding
            if (current != null &&
                current.taskId == taskId &&
                (ledgerInstanceId == null || current.ledgerInstanceId == ledgerInstanceId)
            ) {
                dismissAnimatedInternal(current)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    fun dismiss() {
        val action = {
            showRequestToken++
            pendingTaskId = null
            pendingLedgerInstanceId = null
            pendingAlert = null
            val current = attachedBinding
            if (current != null) dismissAnimatedInternal(current)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun playEnterAnimation(binding: OverlaySheetBinding) {
        if (animatorDurationScale() <= 0f) return
        binding.scrimView.alpha = 0f
        binding.scrimView.animate()
            .alpha(1f)
            .setDuration(ENTER_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .start()

        val sheet = binding.sheetLayout
        sheet.translationY = dpFloat(140f)
        sheet.alpha = 0f
        sheet.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(ENTER_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .start()
    }

    private fun animateSnapBack(binding: OverlaySheetBinding) {
        if (binding.isDismissing || attachedBinding !== binding) return
        if (animatorDurationScale() <= 0f) {
            binding.scrimView.alpha = 1f
            binding.sheetLayout.translationY = 0f
            binding.sheetLayout.alpha = 1f
            return
        }
        binding.scrimView.animate()
            .alpha(1f)
            .setDuration(SNAP_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .start()
        binding.sheetLayout.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(SNAP_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .start()
    }

    private fun dismissAnimatedInternal(binding: OverlaySheetBinding) {
        if (binding.isDismissing) return
        binding.isDismissing = true
        if (attachedBinding !== binding || animatorDurationScale() <= 0f) {
            removeBindingView(binding)
            return
        }

        binding.scrimView.animate()
            .alpha(0f)
            .setDuration(EXIT_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .start()

        val exitDistance = maxOf(binding.sheetLayout.height, dp(220))
        binding.sheetLayout.animate()
            .translationY(exitDistance.toFloat())
            .alpha(0f)
            .setDuration(EXIT_ANIM_MS)
            .setInterpolator(motionInterpolator)
            .withEndAction { removeBindingView(binding) }
            .start()
    }

    private fun dismissImmediateInternal() {
        pendingAlert = null
        attachedBinding?.let(::removeBindingView)
    }

    private fun removeBindingView(binding: OverlaySheetBinding) {
        binding.scrimView.animate().cancel()
        binding.sheetLayout.animate().cancel()
        if (attachedBinding === binding) {
            attachedBinding = null
        }
        runCatching { windowManager.removeViewImmediate(binding.modalRoot) }
            .onFailure { runCatching { windowManager.removeView(binding.modalRoot) } }
    }

    private fun openDraftReview(taskId: String, ledgerInstanceId: String? = null) {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_DRAFT_TASK_ID, taskId)
            val resolvedLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: (appContext as? LedgerApplication)?.currentLedgerInstanceId
            if (!resolvedLedgerId.isNullOrBlank()) {
                putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, resolvedLedgerId)
            }
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun resolveNavigationBarBottomPx(): Int = runCatching {
        windowManager.currentWindowMetrics
            .windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            .bottom
    }.getOrElse { dp(20) }

    private fun animatorDurationScale(): Float = runCatching {
        Settings.Global.getFloat(
            appContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f).coerceAtLeast(0f)

    private fun resolvePalette(): OverlayPalette {
        val isDark = (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (isDark) darkPalette else lightPalette
    }

    private fun roundedRippleDrawable(
        radiusPx: Float,
        fillColor: Int,
        rippleColor: Int,
        strokePx: Int = 0,
        strokeColor: Int = 0,
    ): RippleDrawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokePx > 0) {
                setStroke(strokePx, strokeColor)
            }
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(0xFFFFFFFF.toInt())
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private fun dp(value: Int): Int = dpFloat(value.toFloat()).toInt()

    private fun dpFloat(value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            appContext.resources.displayMetrics,
        )

    private data class OverlayPalette(
        val scrimColor: Int,
        val sheetBg: Int,
        val dividerColor: Int,
        val shadowColor: Int,
        val primaryText: Int,
        val secondaryText: Int,
        val expenseColor: Int,
        val incomeColor: Int,
        val refundColor: Int,
        val needsReviewColor: Int,
        val primaryButtonBg: Int,
        val primaryButtonText: Int,
        val primaryRipple: Int,
        val mutedButtonBg: Int,
        val mutedButtonText: Int,
        val mutedRipple: Int,
        val chipSelectedBg: Int,
        val chipSelectedText: Int,
        val chipSelectedStroke: Int,
        val chipUnselectedBg: Int,
        val chipUnselectedText: Int,
        val cardRipple: Int,
        val grabberColor: Int,
    ) {
        fun amountColor(role: AlertAmountRole): Int = when (role) {
            AlertAmountRole.EXPENSE -> expenseColor
            AlertAmountRole.INCOME -> incomeColor
            AlertAmountRole.REFUND -> refundColor
            AlertAmountRole.NEEDS_REVIEW -> needsReviewColor
        }
    }

    private class OverlaySheetBinding(
        val taskId: String,
        val dbGeneration: Long,
        val ledgerInstanceId: String?,
        var alert: AutomationDraftAlert,
        val modalRoot: OverlayModalRoot,
        val scrimView: View,
        val sheetLayout: OverlayBottomSheetLayout,
        val palette: OverlayPalette,
        val headerRow: LinearLayout,
        val titleView: TextView,
        val subtitleView: TextView,
        val amountView: TextView,
        val laterBtn: TextView,
        val primaryBtn: TextView,
        val accountScroll: HorizontalScrollView?,
        val categoryScroll: HorizontalScrollView?,
        val accountChips: List<Pair<Long, TextView>>,
        val categoryChips: List<Pair<Long?, TextView>>,
        val reimbursementChip: TextView?,
        val aaChip: TextView?,
        val hasActiveAccountLookup: Boolean,
        var selectedAccountId: Long?,
        var selectedCategoryId: Long?,
        var markReimbursement: Boolean,
        var markAa: Boolean,
        var accountSuggestedByMemory: Boolean = false,
        val categoryPreferredAccountIds: Map<Long, Long> = emptyMap(),
        var accountTouched: Boolean = false,
        var categoryTouched: Boolean = false,
        var reimbursementTouched: Boolean = false,
        var aaTouched: Boolean = false,
        var isConfirming: Boolean = false,
        var isDismissing: Boolean = false,
        var quickConfirmGuardUntilMs: Long = 0L,
    )

    @SuppressLint("ViewConstructor")
    private class OverlayModalRoot(
        context: Context,
        private val onBackPressed: () -> Unit,
    ) : FrameLayout(context) {
        private var backInvokedCallback: Any? = null

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val callback = OnBackInvokedCallback { onBackPressed() }
                backInvokedCallback = callback
                runCatching {
                    findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        callback,
                    )
                }
            }
        }

        override fun onDetachedFromWindow() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                (backInvokedCallback as? OnBackInvokedCallback)?.let { callback ->
                    runCatching {
                        findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
                    }
                }
                backInvokedCallback = null
            }
            super.onDetachedFromWindow()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onBackPressed()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    @SuppressLint("ViewConstructor")
    private class OverlayBottomSheetLayout(
        context: Context,
        private val onDragProgress: (Float) -> Unit,
        private val onSnapBack: () -> Unit,
        private val onSwipeDismiss: () -> Unit,
    ) : LinearLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var velocityTracker: VelocityTracker? = null
        private var downRawX = 0f
        private var downRawY = 0f
        private var isDragging = false

        private fun dp(value: Float): Float =
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                resources.displayMetrics,
            )

        private fun addScreenMovement(ev: MotionEvent) {
            val tracker = velocityTracker ?: return
            val copy = MotionEvent.obtain(ev)
            copy.setLocation(ev.rawX, ev.rawY)
            tracker.addMovement(copy)
            copy.recycle()
        }

        private fun recycleTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    recycleTracker()
                    velocityTracker = VelocityTracker.obtain()
                    addScreenMovement(ev)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    isDragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    addScreenMovement(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    return isDragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    recycleTracker()
                    isDragging = false
                    return false
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    recycleTracker()
                    velocityTracker = VelocityTracker.obtain()
                    addScreenMovement(event)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDragging = false
                    super.onTouchEvent(event)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    addScreenMovement(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                        isDragging = true
                        val cancelEvent = MotionEvent.obtain(event).apply {
                            action = MotionEvent.ACTION_CANCEL
                        }
                        super.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                    }
                    if (isDragging) {
                        if (dy >= 0f) {
                            translationY = dy
                            onDragProgress((1f - dy / dp(220f)).coerceIn(0f, 1f))
                        } else {
                            translationY = 0f
                            onDragProgress(1f)
                        }
                        return true
                    }
                    return super.onTouchEvent(event)
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        recycleTracker()
                        return super.onTouchEvent(event)
                    }
                    addScreenMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    recycleTracker()
                    val dy = event.rawY - downRawY
                    isDragging = false
                    val shouldDismiss = dy > dp(56f) || (vy > dp(520f) && dy > dp(16f))
                    if (shouldDismiss) {
                        onSwipeDismiss()
                    } else {
                        onSnapBack()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    recycleTracker()
                    if (isDragging) {
                        isDragging = false
                        onSnapBack()
                        return true
                    }
                    return super.onTouchEvent(event)
                }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        const val EXTRA_OPEN_DRAFT_TASK_ID = "dev.count.ledger.extra.OPEN_DRAFT_TASK_ID"
        const val EXTRA_OPEN_TRANSACTION_ID = "dev.count.ledger.extra.OPEN_TRANSACTION_ID"
        const val EXTRA_CANCEL_ISLAND_TASK_ID = "dev.count.ledger.extra.CANCEL_ISLAND_TASK_ID"
        private const val ENTER_ANIM_MS = 300L
        private const val EXIT_ANIM_MS = 240L
        private const val SNAP_ANIM_MS = 220L

        private val motionInterpolator = DecelerateInterpolator(1.5f)

        private val lightPalette = OverlayPalette(
            scrimColor = 0x59000000,
            sheetBg = 0xFFFFFFFF.toInt(),
            dividerColor = 0x1016191D,
            shadowColor = 0x28000000,
            primaryText = 0xFF16191D.toInt(),
            secondaryText = 0xFF606875.toInt(),
            expenseColor = 0xFF147D4E.toInt(),
            incomeColor = 0xFFC9352B.toInt(),
            refundColor = 0xFF245EDB.toInt(),
            needsReviewColor = 0xFFC76A00.toInt(),
            primaryButtonBg = 0xFF245EDB.toInt(),
            primaryButtonText = 0xFFFFFFFF.toInt(),
            primaryRipple = 0x33FFFFFF,
            mutedButtonBg = 0xFFEEF1F6.toInt(),
            mutedButtonText = 0xFF47505E.toInt(),
            mutedRipple = 0x1816191D,
            chipSelectedBg = 0xFFE3ECFF.toInt(),
            chipSelectedText = 0xFF16346A.toInt(),
            chipSelectedStroke = 0x40245EDB,
            chipUnselectedBg = 0xFFF2F4F8.toInt(),
            chipUnselectedText = 0xFF47505E.toInt(),
            cardRipple = 0x1016191D,
            grabberColor = 0x2616191D,
        )

        private val darkPalette = OverlayPalette(
            scrimColor = 0x73000000,
            sheetBg = 0xFF1D1F23.toInt(),
            dividerColor = 0x18FFFFFF,
            shadowColor = 0x55000000,
            primaryText = 0xFFF3F5F8.toInt(),
            secondaryText = 0xFF9BA3B0.toInt(),
            expenseColor = 0xFF47C48E.toInt(),
            incomeColor = 0xFFF27D6D.toInt(),
            refundColor = 0xFF6CA4FF.toInt(),
            needsReviewColor = 0xFFF5A642.toInt(),
            primaryButtonBg = 0xFF2E6BE6.toInt(),
            primaryButtonText = 0xFFFFFFFF.toInt(),
            primaryRipple = 0x33FFFFFF,
            mutedButtonBg = 0xFF2C3037.toInt(),
            mutedButtonText = 0xFFD4D9E2.toInt(),
            mutedRipple = 0x22FFFFFF,
            chipSelectedBg = 0xFF243550.toInt(),
            chipSelectedText = 0xFFD8E6FF.toInt(),
            chipSelectedStroke = 0x4D8EB7FF,
            chipUnselectedBg = 0xFF282C33.toInt(),
            chipUnselectedText = 0xFFC4CAD4.toInt(),
            cardRipple = 0x18FFFFFF,
            grabberColor = 0x38FFFFFF,
        )

        fun shared(context: Context): AutomationOverlayController {
            val appContext = context.applicationContext ?: context
            return (appContext as? LedgerApplication)?.overlayController
                ?: AutomationOverlayController(appContext)
        }

        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
