package dev.count.ledger

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.count.ledger.data.ExpenseDraft
import dev.count.ledger.data.ExpenseItem
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.data.SettlementFlags
import dev.count.ledger.ui.FoundationViewModel
import dev.count.ledger.ui.LedgerApp
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var activity: MainActivity? = null
    private lateinit var context: Context
    private lateinit var database: LedgerDatabase
    private lateinit var repository: FoundationRepository
    private val name = "regression-${UUID.randomUUID()}.db"
    private val store = ViewModelStore()

    @Before fun open() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = LedgerDatabase.open(context, name)
        repository = FoundationRepository(database)
        repository.openLedger()
    }

    private fun closeActivityAndDrainDb() {
        val current = activity
        instrumentation.runOnMainSync {
            if (current != null && !current.isDestroyed) {
                current.setContent {}
                current.finish()
            }
            store.clear()
        }
        if (current != null) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                var destroyed = false
                instrumentation.runOnMainSync {
                    destroyed = current.isDestroyed ||
                        runCatching { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(current) }
                            .getOrNull() == Stage.DESTROYED
                }
                if (destroyed) break
                SystemClock.sleep(50)
            }
            instrumentation.waitForIdleSync()
        }
        activity = null
        if (::database.isInitialized && database.isOpen) {
            val txLatch = java.util.concurrent.CountDownLatch(1)
            runCatching { database.transactionExecutor.execute { txLatch.countDown() } }
                .onSuccess { txLatch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
            val queryLatch = java.util.concurrent.CountDownLatch(1)
            runCatching { database.queryExecutor.execute { queryLatch.countDown() } }
                .onSuccess { queryLatch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
        }
    }

    @After fun close() {
        closeActivityAndDrainDb()
        if (::database.isInitialized) database.close()
        context.deleteDatabase(name)
    }

    @Test(timeout = 240000) fun p57SettlementReceiptFilteringDetailEntryAndAllocationSheet(): Unit = runBlocking {
        val cny = repository.saveAccount(
            null, "报销AA账户", "CASH", "5000.00", LocalDate.now().minusDays(1).toString(), null, 0,
        )
        val now = System.currentTimeMillis() - 120_000
        val ordinary = repository.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), cny, 5000,
            now, 480, merchant = "普通便当"))
        val reimbOpen = repository.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), cny, 30000,
            now + 1000, 480, merchant = "出差高铁"), settlements = SettlementFlags(reimbursement = true))
        val aaOpen = repository.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), cny, 20000,
            now + 2000, 480, merchant = "聚餐AA"), settlements = SettlementFlags(aa = true))
        val reimbClosed = repository.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), cny, 10000,
            now + 3000, 480, merchant = "已结束差旅"), settlements = SettlementFlags(reimbursement = true))
        repository.ledger.setSettlementClosed(reimbClosed, "REIMBURSEMENT", 1, true)

        launch()
        // 普通支出不能直接登记报销或 AA 回款。
        reveal("查看全部"); click("查看全部"); openBill(ordinary)
        reveal("开启结算事项", "账单详情列表")
        assertNull(findNode { it.text?.toString() == "新增报销 / AA 到账" })
        assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))

        // 只开启 AA 的支出只能登记 AA 回款。
        openBill(aaOpen)
        reveal("新增报销 / AA 到账", "账单详情列表"); click("新增报销 / AA 到账")
        node { it.text?.toString() == "AA 回款" }
        click("到账类型")
        node { it.viewIdResourceName == "选项-AA_RECEIPT" }
        assertNull(findNode { it.viewIdResourceName == "选项-REIMBURSEMENT" })
        choose("AA_RECEIPT")
        repeat(4) {
            if (findNode { it.viewIdResourceName == "首页记账" } == null) {
                assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                SystemClock.sleep(500)
            }
        }
        node { it.viewIdResourceName == "首页记账" }

        // 从首页进入，确认 AA 候选过滤，并清空刚选中的消费。
        clickQuickEntry()
        val tab = categoryTab("返还", "记账类型")
        if (!tab.isSelected) assertTrue(tab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        categoryTab("返还", "记账类型", requireSelected = true)
        click("到账类型"); choose("AA_RECEIPT")
        click("收款账户"); choose(cny.toString())
        reveal("关联原消费", "记账表单滚动")
        clickTag("关联原消费")
        node { it.viewIdResourceName == "选项-$aaOpen" }
        assertNull(findNode { it.viewIdResourceName == "选项-$ordinary" })
        assertNull(findNode { it.viewIdResourceName == "选项-$reimbOpen" })
        assertNull(findNode { it.viewIdResourceName == "选项-$reimbClosed" })
        clickTag("选项-$aaOpen")
        node { it.viewIdResourceName == "选项-$aaOpen" && (it.isSelected || it.isFullyChecked) }
        clickTag("选项-none")
        node { it.viewIdResourceName == "选项-none" && (it.isSelected || it.isFullyChecked) }
        click("确定（0）")
        waitForDialogDismissal()

        // 保存未分配的报销到账，再从详情页分配。
        reveal("到账类型", backwards = true)
        click("到账类型"); choose("REIMBURSEMENT")
        reveal("收款账户", backwards = true)
        click("收款账户"); choose(cny.toString())
        input("实收金额", "120.00")
        click("保存")
        waitForTextGone("保存")
        val receiptId = repository.ledger.transactions.first().single { it.type == "REIMBURSEMENT" }.id
        assertEquals(0L, repository.ledger.detail(receiptId)!!.allocatedMinor)

        reveal("查看全部"); click("查看全部"); openBill(receiptId)
        reveal("管理分配", "账单详情列表"); click("管理分配")
        reveal("新增分配", "分配列表"); click("新增分配")
        node { it.text?.toString() == "选择目标消费" }
        node { it.viewIdResourceName == "选项-$reimbOpen" }
        assertNull(findNode { it.viewIdResourceName == "选项-$ordinary" })
        assertNull(findNode { it.viewIdResourceName == "选项-$aaOpen" })
        assertNull(findNode { it.viewIdResourceName == "选项-$reimbClosed" })
        assertNull(findNode { it.text?.toString()?.contains("#$reimbOpen") == true })
        clickTag("选项-$reimbOpen")
        input("分配金额", "120.00")
        click("保存分配")
        waitForTextGone("保存分配")
        node { it.viewIdResourceName == "有效分配-$reimbOpen" }
        node { it.text?.toString() == "出差高铁" }
        node { it.text?.toString()?.contains("分配 120.00") == true }
        node { it.text?.toString() == "120.00" }
        assertEquals(12000L, repository.ledger.detail(receiptId)!!.allocatedMinor)
    }

    @Test(timeout = 60000) fun accountPresetsFillNamesAndPreserveManualInput() {
        launch()
        click("账户")
        click("添加账户")
        assertContentBelowTopBar("账户名称")
        assertNull(findNode { it.text?.toString() == "支付宝" })
        input("期初金额", "12.34")
        openAccountPresetGroup("BANK")
        input("选项搜索", "工商")
        assertSelectorAboveNavigationBar()
        choose("icbc")
        node { it.viewIdResourceName == "账户名称" && it.text?.toString() == "中国工商银行储蓄卡" }
        openAccountPresetGroup("WALLET")
        input("选项搜索", "微信")
        choose("wechat")
        node { it.viewIdResourceName == "账户名称" && it.text?.toString() == "微信钱包" }
        openAccountPresetGroup("PLATFORM")
        input("选项搜索", "拼多多")
        choose("pinduoduo")
        node { it.viewIdResourceName == "账户名称" && it.text?.toString() == "拼多多" }
        input("账户名称", "旅行备用金")
        openAccountPresetGroup("BANK")
        input("选项搜索", "建设")
        choose("ccb")
        node { it.viewIdResourceName == "账户名称" && it.text?.toString() == "旅行备用金" }
        node { it.viewIdResourceName == "期初金额" && it.text?.toString() == "12.34" }
        clickTag("保存")
        waitForTextGone("保存")
        node { it.text?.toString() == "资产合计" }
        val account = runBlocking { repository.accounts.first { it.isNotEmpty() }.single() }
        assertEquals("旅行备用金", account.name)
        assertEquals("BANK", account.accountType)
        assertEquals("brand:ccb", account.iconKey)
        assertEquals(1234L, account.openingMinor)
        click("旅行备用金")
        click("编辑账户")
        node { it.text?.toString() == "建设银行" }
        click("图标")
        choose("cash")
        node { it.text?.toString() == "现金" }
        clickTag("保存")
        waitForTextGone("保存")
        node { it.text?.toString() == "当前余额" }
        assertEquals("cash", runBlocking { repository.accounts.first().single().iconKey })
    }

    @Test
    fun boundedHistoryReplacesOldVotesWithoutReprocessingTheLedger(): Unit = runBlocking {
        val at = 1_762_000_000_000L
        val account = repository.saveAccount(null, "学习窗口测试", "BANK", "1000", "2025-10-01", null, 0)
        val category = repository.saveCategory(null, "学习窗口分类", "EXPENSE", null, null, 0)
        repository.setBuiltinCategoryLexiconEnabled(false)
        val oldRows = mutableListOf<Long>()
        repeat(125) { index ->
            val id = repository.ledger.saveExpense(ExpenseDraft(
                operationKey = "habit-window-$index", accountId = account, amount = 100L,
                occurredAt = at + index * 1000L, utcOffsetMin = 480, categoryId = category,
                merchant = if (index < 5) "旧商户" else "近期商户",
                items = listOf(ExpenseItem("样本商品", null)),
            ))
            if (index < 3) oldRows += id
        }
        val rules = repository.memoryRules
        assertEquals(listOf(5, 120), rules.learnedHabits().map { it.sampleCount }.sorted())
        assertEquals(category, rules.resolveSuggestionInTransaction("EXPENSE", null, "旧商户", null).categoryId)
        val other = repository.saveCategory(null, "例外交易", "EXPENSE", null, null, 0)
        repository.ledger.saveExpense(ExpenseDraft("once", account, 50L, at + 200000L, 480,
            categoryId = other, merchant = "旧商户"))
        assertEquals(category, rules.resolveSuggestionInTransaction("EXPENSE", null, "旧商户", null).categoryId)
        repository.ledger.softDeleteBatch(oldRows.map { it to 1L })
        assertNull(rules.resolveSuggestionInTransaction("EXPENSE", null, "旧商户", null).categoryId)
        repository.ledger.restoreBatch(oldRows.map { it to 2L })
        assertEquals(category, rules.resolveSuggestionInTransaction("EXPENSE", null, "旧商户", null).categoryId)
        rules.forgetMerchant("旧商户")
        assertNull(rules.resolveSuggestionInTransaction("EXPENSE", null, "旧商户", null).categoryId)
        val times = List(12) {
            kotlin.system.measureNanoTime {
                val suggestion = rules.resolveSuggestionInTransaction(
                    "EXPENSE", null, "近期商户", null, listOf("样本商品"),
                )
                assertEquals(category, suggestion.categoryId)
                assertEquals(account, suggestion.fallbackAccountId)
            }
        }.sorted()
        android.util.Log.i("CountHabitTest", "120 rows, 12 queries, medianUs=${times[6] / 1000}, maxUs=${times.last() / 1000}")
    }

    private fun launch() {
        val model = ViewModelProvider(store, FoundationViewModel.factory(repository))[FoundationViewModel::class.java]
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "am start -W -n ${context.packageName}/dev.count.ledger.MainActivity")).use { it.readBytes() }
        val deadline = SystemClock.uptimeMillis() + 10000
        while (activity == null && SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync {
                activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull()
            }
            if (activity == null) SystemClock.sleep(50)
        }
        assertNotNull("MainActivity did not resume", activity)
        instrumentation.runOnMainSync {
            activity!!.setContent { LedgerApp(model) }
        }
        nodeWithin(25000) { it.text?.toString() == "本月支出" }
    }

    private val ui get() = instrumentation.uiAutomation

    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) ui.clearCache()
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (predicate(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { find(it)?.let { hit -> return hit } }
            return null
        }
        return ui.rootInActiveWindow?.let(::find)
    }

    private fun nodeWithin(timeout: Long, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            findNode(predicate)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected accessibility node was not found")
    }

    private fun node(predicate: (AccessibilityNodeInfo) -> Boolean) = nodeWithin(10_000, predicate)
    private fun clickableParent(n: AccessibilityNodeInfo) =
        generateSequence(n) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }

    private fun click(label: String, byTag: Boolean = false) {
        ui.waitForIdle(500, 5000)
        val target = node {
            val matches = if (byTag) it.viewIdResourceName == label
                else it.text?.toString() == label || it.contentDescription?.toString() == label
            matches && it.isVisibleToUser && clickableParent(it) != null
        }
        assertTrue("Click failed for $label", requireNotNull(clickableParent(target))
            .performAction(AccessibilityNodeInfo.ACTION_CLICK))
        ui.waitForIdle(500, 5000)
    }

    private fun clickTag(tag: String) = click(tag, byTag = true)

    private fun input(tag: String, value: String) {
        ui.waitForIdle(500, 5000)
        val field = node { it.viewIdResourceName == tag && it.isEditable && it.isEnabled }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        assertTrue("Input failed for $tag", field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        node { it.viewIdResourceName == tag && it.text?.toString() == value }
    }

    private fun waitForTextGone(label: String) {
        fun remains() = findNode {
            it.isVisibleToUser && (it.text?.toString() == label ||
                it.contentDescription?.toString() == label || it.viewIdResourceName == label)
        } != null
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (remains() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        assertFalse("$label remained visible", remains())
    }

    private fun choose(id: String) {
        clickTag("选项-$id")
        waitForDialogDismissal()
    }

    private fun waitForDialogDismissal() {
        waitForTextGone("取消")
        ui.waitForIdle(500, 5000)
    }

    private fun openBill(id: Long) {
        ui.waitForIdle(500, 5000)
        val tag = "账单-$id"
        val list = "全部账单列表"
        node { it.viewIdResourceName == list && it.isVisibleToUser }
        for (action in listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            for (step in 1..12) {
                if (findNode { it.viewIdResourceName == tag && it.isVisibleToUser } != null) break
                if (!node { it.viewIdResourceName == list }.performAction(action)) break
                ui.waitForIdle(250, 3000)
            }
        }
        clickTag(tag)
        node { it.text?.toString() == "账单详情" }
    }

    private fun reveal(label: String, scrollTag: String? = null, backwards: Boolean = false) {
        fun matches(n: AccessibilityNodeInfo) = n.isVisibleToUser &&
            (n.text?.toString() == label || n.viewIdResourceName == label)
        val action = if (backwards) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        repeat(24) {
            if (findNode(::matches) != null) return
            val scroller = node {
                matches(it) || if (scrollTag == null) it.className == "android.widget.ScrollView"
                    else it.viewIdResourceName == scrollTag
            }
            if (matches(scroller)) return
            scroller.performAction(action)
            SystemClock.sleep(150)
        }
        node(::matches)
    }

    private fun assertContentBelowTopBar(tag: String) {
        ui.waitForIdle(500, 5000)
        val bar = Rect()
        val content = Rect()
        node { it.viewIdResourceName == "二级页面顶栏" }.getBoundsInScreen(bar)
        node { it.viewIdResourceName == tag }.getBoundsInScreen(content)
        assertFalse(bar.isEmpty || content.isEmpty)
        val minimumGap = 16 * context.resources.displayMetrics.density - 1
        assertTrue("Content $tag touches top bar: $bar, $content", content.top - bar.bottom >= minimumGap)
    }

    private fun openAccountPresetGroup(type: String) {
        click("账户类型")
        assertTrue(node { it.viewIdResourceName == "选项-$type" }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        node { it.viewIdResourceName == "自定义账户-$type" }
    }

    private fun assertSelectorAboveNavigationBar() {
        var safeBottom = 0
        instrumentation.runOnMainSync {
            val window = activity!!.window
            val inset = window.decorView.rootWindowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            safeBottom = activity!!.windowManager.currentWindowMetrics.bounds.bottom - inset
        }
        val bounds = Rect()
        val deadline = SystemClock.uptimeMillis() + 3000
        while (SystemClock.uptimeMillis() < deadline) {
            val footer = clickableParent(node { it.text?.toString() == "取消" })
            if (footer != null && footer.refresh()) {
                footer.getBoundsInScreen(bounds)
                if (!bounds.isEmpty && bounds.bottom <= safeBottom) return
            }
            SystemClock.sleep(50)
        }
        fail("Cannot verify selector footer above navigation bar: $bounds, safe bottom $safeBottom")
    }

    private fun waitForQuickEntryGone() {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (findNode { it.contentDescription?.toString() == "记账" && it.isVisibleToUser } != null && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
        }
        assertNull("Quick entry remained after page transition", findNode { it.contentDescription?.toString() == "记账" && it.isVisibleToUser })
    }

    private fun clickQuickEntry() {
        val fab = node { it.contentDescription?.toString() == "记账" && it.isVisibleToUser }
        assertTrue(fab.isEnabled)
        assertTrue(requireNotNull(clickableParent(fab)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        node { it.viewIdResourceName == "实付金额" }
        ui.waitForIdle(500, 5000)
        waitForQuickEntryGone()
        SystemClock.sleep(500)
        ui.waitForIdle(500, 5000)
    }

    private fun categoryTab(
        label: String,
        containerTag: String? = null,
        requireSelected: Boolean = false,
    ): AccessibilityNodeInfo {
        // The tab label may be on a child of the selectable node.
        fun tabFor(info: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            generateSequence(info) { it.parent }
                .takeWhile { containerTag == null || it.viewIdResourceName != containerTag }
                .firstOrNull { it.isSelected || it.isClickable }

        val labelNode = node { info ->
            info.isVisibleToUser && info.text?.toString() == label &&
                (containerTag == null || generateSequence(info) { it.parent }.any { it.viewIdResourceName == containerTag }) &&
                tabFor(info)?.let { !requireSelected || it.isSelected } == true
        }
        return requireNotNull(tabFor(labelNode)) { "No selectable tab for $label" }
    }
}
