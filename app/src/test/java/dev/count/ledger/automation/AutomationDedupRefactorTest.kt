package dev.count.ledger.automation

import dev.count.ledger.data.ExpenseItem
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationDedupRefactorTest {
    private val captureAt = LocalDateTime.of(2026, 12, 16, 12, 50, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun healsMeituanWrapped31DigitTradeIdWithCopyAndRejectsUnclosedTruncation() {
        val full31 = "2612161110040602703105995029914"
        val prefix28 = "2612161110040602703105995029"
        val tailWithCopy = "914 复制"

        // 1. Split across nodes with trailing "914 复制" closure -> recovers full 31-digit ID
        val splitNodesSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
            lines = listOf(
                "账单详情",
                "比格比萨自助",
                "-55.45",
                "交易成功",
                "下单时间",
                "2026-12-16 12:48:56",
                "支付方式",
                "中国工商银行储蓄卡(7619)",
                "交易单号",
                prefix28,
                tailWithCopy,
                "订单详情",
                "比格比萨单人自助餐",
            ),
        )
        val parsedSplit = (MultiPlatformPaymentParser.parse(splitNodesSnap) as WeChatParseOutcome.Accepted).draft
        assertEquals(full31, parsedSplit.tradeId)
        assertEquals(listOf(full31), parsedSplit.platformTradeIds)
        assertEquals(listOf("比格比萨单人自助餐"), parsedSplit.itemNames)

        // 2. Soft newline inside single node + "复制" -> recovers full 31-digit ID
        val softNewlineSnap = splitNodesSnap.copy(
            lines = listOf(
                "账单详情",
                "比格比萨自助",
                "-55.45",
                "交易成功",
                "下单时间：2026-12-16 12:48:56",
                "交易单号",
                "$prefix28\n$tailWithCopy",
            ),
        )
        val parsedSoft = (MultiPlatformPaymentParser.parse(softNewlineSnap) as WeChatParseOutcome.Accepted).draft
        assertEquals(full31, parsedSoft.tradeId)

        // 3. Split across 3 nodes: prefix28, "914", "复制" -> recovers full 31-digit ID
        val threeNodeSnap = splitNodesSnap.copy(
            lines = listOf(
                "账单详情",
                "比格比萨自助",
                "-55.45",
                "交易成功",
                "下单时间：2026-12-16 12:48:56",
                "交易单号",
                prefix28,
                "914",
                "复制",
            ),
        )
        val parsedThreeNode = (MultiPlatformPaymentParser.parse(threeNodeSnap) as WeChatParseOutcome.Accepted).draft
        assertEquals(full31, parsedThreeNode.tradeId)

        // 4. Unclosed split digits without "复制" -> strictly rejected (never stores truncated 28-digit prefix)
        val unclosedSnap = splitNodesSnap.copy(
            lines = listOf(
                "账单详情",
                "比格比萨自助",
                "-55.45",
                "交易成功",
                "下单时间：2026-12-16 12:48:56",
                "交易单号",
                prefix28,
                "914 展开",
            ),
        )
        val parsedUnclosed = (MultiPlatformPaymentParser.parse(unclosedSnap) as WeChatParseOutcome.Accepted).draft
        assertNull(parsedUnclosed.tradeId)
        assertTrue(parsedUnclosed.platformTradeIds.isEmpty())
    }

    @Test
    fun extractsMultiItemDishesAndHandlesScrolledMeituanAndJdWebActivityBillDetails() {
        // 1. Scrolled Meituan wallet bill detail (top "账单详情" scrolled out, "订单详情" section visible with 2 dishes)
        val scrolledMeituan = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                lines = listOf(
                    "麻辣代表",
                    "-29.80",
                    "当前状态",
                    "交易成功",
                    "下单时间",
                    "2026-12-16 12:09:12",
                    "支付方式",
                    "美团月付",
                    "交易单号",
                    "2612161110040602703105995029888 复制",
                    "订单详情",
                    "非遗麻辣拌",
                    "×1",
                    "7素5荤单人餐",
                    "x1",
                    "账单服务",
                    "对此订单有疑问",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, scrolledMeituan.pageType)
        assertEquals("2612161110040602703105995029888", scrolledMeituan.tradeId)
        assertEquals(listOf("非遗麻辣拌", "7素5荤单人餐"), scrolledMeituan.itemNames)

        val mtPayload = AutomationDraftPayload.fromParsed("op-mt", scrolledMeituan, 480, namespace = "MEITUAN")
        assertEquals("麻辣代表 · 非遗麻辣拌、7素5荤单人餐", mtPayload.note)
        assertTrue(mtPayload.noteAutoGenerated)

        // 2. JD real-device com.jingdong.app.mall.WebActivity wallet bill detail
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jingdong.app.mall.WebActivity"),
        )
        val jdWebBill = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.JD.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.jingdong.app.mall.WebActivity",
                lines = listOf(
                    "账单详情",
                    "京东平台商户",
                    "-42.90",
                    "交易成功",
                    "支付方式",
                    "工商银行储蓄卡 (6384) >",
                    "创建时间",
                    "2026-12-17 11:20:36",
                    "商户单号",
                    "1314222612171120360000000099 复制",
                    "服务详情",
                    "共2笔订单",
                    "得宝抽纸4层90抽",
                    "维达湿巾家庭装",
                    "账单管理",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, jdWebBill.pageType)
        assertEquals("1314222612171120360000000099", jdWebBill.tradeId)
        assertEquals(listOf("得宝抽纸4层90抽", "维达湿巾家庭装"), jdWebBill.itemNames)
        val jdPayload = AutomationDraftPayload.fromParsed("op-jd", jdWebBill, 480, namespace = "JD")
        assertEquals("得宝抽纸4层90抽、维达湿巾家庭装", jdPayload.note)
        assertTrue(jdPayload.noteAutoGenerated)
    }

    @Test
    fun pureLocalNoteSynthesizerFiltersGenericWordsDeduplicatesContainmentAndUpgradesOnMerge() {
        // Generic platform words produce null note
        assertEquals(
            null to false,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(null, false, "美团支付", emptyList()),
        )
        assertEquals(
            null to false,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(null, false, "京东平台商户", emptyList()),
        )
        // Containment dedup: item already contains merchant
        assertEquals(
            "比格比萨单人自助餐" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(null, false, "比格比萨", listOf("比格比萨单人自助餐")),
        )
        // Single item
        assertEquals(
            "麻辣代表 · 非遗麻辣拌" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(null, false, "麻辣代表", listOf("非遗麻辣拌")),
        )
        assertEquals(
            "麻辣代表 · 非遗麻辣拌、鱼豆腐、冰红茶" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(
                null,
                false,
                "麻辣代表",
                listOf("非遗麻辣拌", "鱼豆腐", "冰红茶"),
            ),
        )
        assertEquals(
            "肯德基 · 香辣鸡腿堡" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(
                null, false, "肯德基", listOf("香辣鸡腿堡 等 3 件", "香辣鸡腿堡 ×1", "等2件"),
            ),
        )
        assertEquals(
            "香辣鸡腿堡" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome("香辣鸡腿堡等3件", true, null, emptyList()),
        )
        val manyItems = listOf("汉堡", "薯条", "可乐", "鸡翅")
        assertEquals(
            "汉堡、薯条、可乐" to true,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome(null, false, "美团支付", manyItems),
        )
        // User explicit payment remark always wins
        assertEquals(
            "帮同事代付" to false,
            AutomationNoteSynthesizer.synthesizeForExpenseOrIncome("帮同事代付", false, "麻辣代表", listOf("非遗麻辣拌")),
        )

        // Frame 1 brief payment (amount only, generic merchant) -> Frame 2 live delivery order detail (store + 3 dishes)
        val briefFrame = WeChatParsedDraft(
            amountMinor = 3000L,
            amountStatus = AmountExtractionStatus.EXACT,
            merchant = "美团",
            occurredAtEpochMs = captureAt,
            timeEvidenced = false,
            tradeId = null,
            rawSummary = "美团支付",
            evidenceLines = listOf("支付成功", "¥30.00"),
            paymentChannelHint = "工商银行储蓄卡(****)",
            pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
        )
        val initialPayload = AutomationDraftPayload.fromParsed("op-live", briefFrame, 480, namespace = "MEITUAN")
        assertNull(initialPayload.note)

        // Frame 2 arrives with delayed discount (28.00 + 2.00 == 30.00) + specific store + 2 dishes!
        val deliveryAndDiscountFrame = WeChatParsedDraft(
            amountMinor = 2800L,
            amountStatus = AmountExtractionStatus.EXACT,
            merchant = "肯德基宅急送",
            occurredAtEpochMs = captureAt + 1_200L,
            timeEvidenced = false,
            tradeId = null,
            rawSummary = "美团订单",
            evidenceLines = listOf("商家已接单", "肯德基宅急送"),
            pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
            itemNames = listOf("香辣鸡腿堡", "薯条中份"),
            discountMinor = 200L,
        )
        val merged = initialPayload.mergeDuplicateObservation(
            parsed = deliveryAndDiscountFrame,
            preferMoreSpecificMerchant = true,
            existingNamespace = "MEITUAN",
            incomingNamespace = "MEITUAN",
        )
        // Intrinsic discount refinement (28.00 + 2.00 == 30.00) updates actual paid amount even on regular merge!
        assertEquals(2800L, merged.amountMinor)
        assertEquals(2800L, merged.observedAmountMinor)
        assertEquals(200L, merged.discountMinor)
        assertEquals("肯德基宅急送", merged.merchant)
        assertEquals(listOf(ExpenseItem("香辣鸡腿堡"), ExpenseItem("薯条中份")), merged.items)
        assertEquals("肯德基宅急送 · 香辣鸡腿堡、薯条中份", merged.note)
        assertTrue(merged.noteAutoGenerated)
    }

    @Test
    fun suspectedDuplicateAlertDisablesQuickConfirmAndWiresResolveSameActions() {
        val suspected = AutomationDraftAlert(
            taskId = "task-dup-1",
            sourcePackage = AutomationPlatform.MEITUAN.primaryPackage,
            pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
            transactionType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            amountMinor = 5545L,
            amountStatus = AmountExtractionStatus.EXACT,
            merchant = "比格比萨自助",
            matchedAccountId = 1L,
            matchedAccountName = "工商银行储蓄卡",
            matchedCategoryId = 2L,
            matchedCategoryName = "餐饮",
            isSuspectedDuplicate = true,
            advisoryNotice = "疑似与已有记录重复，请核对是否为同一笔交易。",
        )
        assertFalse(suspected.canQuickConfirm)
        assertFalse(suspected.canQuickConfirmWithAccount(1L))
        assertFalse(suspected.canQuickConfirmWith(1L, 2L))
        assertEquals(AlertAmountRole.NEEDS_REVIEW, suspected.amountSemanticRole())
        assertEquals("−55.45", suspected.liveUpdateShortCriticalText())
        assertEquals("美团 · 疑似重复", suspected.liveUpdateSubText())
        assertTrue(suspected.overlaySubtitle().contains("疑似重复"))
        assertTrue(suspected.overlayHeaderHint().contains("重复"))
        assertTrue(suspected.copy(advisoryNotice = null).overlayHeaderHint().contains("疑似重复"))

        val json = HyperIslandPayloadBuilder.buildDraftFocusParamJson(suspected, isUpdate = false)
        assertTrue(json.contains("#F5A642"))
        assertTrue(json.contains("\"actionTitle\":\"是同一笔\""))
        assertTrue(json.contains("\"action\":\"${HyperIslandPayloadBuilder.ACTION_KEY_LATER}\""))
        assertTrue(json.contains("\"actionTitle\":\"去核对\""))
        assertTrue(json.contains("\"action\":\"${HyperIslandPayloadBuilder.ACTION_KEY_REVIEW}\""))
        assertFalse(json.contains("直接入账"))
    }

    @Test
    fun sevenPlatformWindowPolicyCoversJdWebActivityDirectAccessAndBlocksNonPaymentPages() {
        assertEquals(7, AutomationPlatform.entries.size)
        // JD wallet WebActivity direct access + scroll capture enabled, while MessageCenter is blocked
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jingdong.app.mall.WebActivity"),
        )
        assertTrue(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.JD, "com.jingdong.app.mall.WebActivity"))
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.message.messagecenter3.MessageCenterActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.WECHAT, "com.tencent.mm.ui.LauncherUI"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.eh.framework.EHContainerActivity"),
        )
    }

    @Test
    fun manualAccountCategoryMerchantEditsDoNotBlockObservedHistoryEvidenceDedup() {
        val snap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
            lines = listOf(
                "账单详情",
                "比格比萨自助",
                "-55.45",
                "交易成功",
                "下单时间：2026-12-16 12:48:56",
                "支付方式：中国工商银行储蓄卡(7619)",
            ),
        )
        val first = (MultiPlatformPaymentParser.parse(snap) as WeChatParseOutcome.Accepted).draft
        val editedPayload = AutomationDraftPayload.fromParsed("op-edit", first, 480, namespace = "MEITUAN").copy(
            accountId = 99L,
            categoryId = 88L,
            merchant = "手改店名",
            note = "手改备注",
            editedFields = setOf(
                DraftFieldKeys.ACCOUNT,
                DraftFieldKeys.CATEGORY,
                DraftFieldKeys.MERCHANT,
                DraftFieldKeys.NOTE,
            ),
        )
        val revealedWithId = first.copy(
            tradeId = "2612161110040602703105995029914",
            platformTradeIds = listOf("2612161110040602703105995029914"),
        )
        assertTrue(
            dev.count.ledger.data.RecognitionIdentityHelpers.sameHistoryEvidence(
                payload = editedPayload,
                incoming = revealedWithId,
                identityKinds = emptyList(),
                platform = AutomationPlatform.MEITUAN,
                posted = true,
            ),
        )
        assertFalse(
            dev.count.ledger.data.RecognitionIdentityHelpers.sameHistoryEvidence(
                payload = editedPayload.copy(tradeId = "2612161110040602703105995029000"),
                incoming = revealedWithId,
                identityKinds = emptyList(),
                platform = AutomationPlatform.MEITUAN,
                posted = true,
            ),
        )
    }

    @Test
    fun realDeviceMeituanHybridCashierToWmOrderDetailExtractsStoreThreeDishesAndMergesCleanly() {
        val cashierSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.meituan.android.hybridcashier.HybridCashierActivity",
            lines = listOf(
                "支付成功",
                "¥22.39",
                "支付方式",
                "中国工商银行储蓄卡(****)",
                "本单使用【借记卡】支付成功",
                "完成",
            ),
        )
        val cashierDraft = (MultiPlatformPaymentParser.parse(cashierSnap) as WeChatParseOutcome.Accepted).draft
        assertEquals(2239L, cashierDraft.amountMinor)
        assertNull(cashierDraft.merchant)

        val initialPayload = AutomationDraftPayload.fromParsed("op-wm", cashierDraft, 480, namespace = "MEITUAN")
            .copy(accountId = 7L)
        assertNull(initialPayload.note)

        val wmDetailSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt + 2_000L,
            rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
            checkoutAmountHintMinor = 2239L,
            lines = listOf(
                "18:11-18:21预计送达",
                "商家正在备餐",
                "餐品制作中，请耐心等待",
                "准时宝保障中",
                "订单信息",
                "配送地址",
                "测试路17号院",
                "测试(先生) 180****0000",
                "修改",
                "支付方式/期望时间等",
                "商品费用",
                "喜尚杂粮煎饼（南宫店）",
                "进商家粉丝群",
                "鸡肉肠（双汇）",
                "¥",
                "2.99",
                "1个",
                "¥2.99",
                "x",
                "1",
                "里脊煎饼",
                "¥",
                "19.8",
                "1个，微辣，要葱花，要香菜，油条",
                "¥19.8",
                "x",
                "1",
                "手抓饼＋烤肠",
                "¥",
                "14.8",
                "1人份，番茄酱+沙拉酱",
                "¥14.8",
                "x",
                "1",
                "剩余商品",
                "打包费",
                "¥",
                "2.8",
                "用户配送费",
                "¥3.6",
                "免配送费",
                "准时宝",
                "白金会员免费",
                "已用1张美团红包",
                "-",
                "¥",
                "13",
                "合计",
                "已优惠16.6元",
                "¥",
                "22.39",
            ),
        )
        val wmDraft = (MultiPlatformPaymentParser.parse(wmDetailSnap) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, wmDraft.pageType)
        assertEquals(2239L, wmDraft.amountMinor)
        assertEquals("Order-detail red packets / item promos must NOT be recorded as payment discount!", 0L, wmDraft.discountMinor)
        assertNull("Compound heading '支付方式/期望时间等' must NOT become paymentChannelHint!", wmDraft.paymentChannelHint)
        assertFalse(
            WeChatAccountMatcher.channelsConflict(
                cashierDraft.paymentChannelHint,
                cashierDraft.ephemeralCardTail4,
                wmDraft.paymentChannelHint,
                wmDraft.ephemeralCardTail4,
                AutomationPlatform.MEITUAN,
            ),
        )
        assertEquals("喜尚杂粮煎饼（南宫店）", wmDraft.merchant)
        assertEquals(listOf("鸡肉肠（双汇）", "里脊煎饼", "手抓饼＋烤肠"), wmDraft.itemNames)

        val merged = initialPayload.mergeDuplicateObservation(
            parsed = wmDraft,
            preferMoreSpecificMerchant = true,
            existingNamespace = "MEITUAN",
            incomingNamespace = "MEITUAN",
        )
        assertEquals(2239L, merged.amountMinor)
        assertEquals(7L, merged.accountId)
        assertEquals("喜尚杂粮煎饼（南宫店）", merged.merchant)
        assertEquals("喜尚杂粮煎饼（南宫店） · 鸡肉肠（双汇）、里脊煎饼、手抓饼＋烤肠", merged.note)
        assertTrue(merged.noteAutoGenerated)
    }

    @Test
    fun sameKnownChannelOrBankCorroboratesMaskedBankCardAgainstConcreteCardWhileBlockingConflicts() {
        // Masked ICBC debit on HybridCashierActivity vs concrete ICBC debit (6384) on Wallet Bill Detail -> MATCH
        assertTrue(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "中国工商银行储蓄卡(****)",
                hintB = "工商银行储蓄卡(6384)",
                tail4B = "6384",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        assertTrue(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "中国工商银行储蓄卡()",
                hintB = "中国工商银行储蓄卡(7619)",
                tail4B = "7619",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Same wallet/credit channel -> MATCH
        assertTrue(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "美团月付",
                hintB = "美团月付",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Different bank -> BLOCK
        assertFalse(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "中国工商银行储蓄卡(****)",
                hintB = "招商银行储蓄卡(6384)",
                tail4B = "6384",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Different polarity (debit vs credit) -> BLOCK
        assertFalse(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "中国工商银行储蓄卡(****)",
                hintB = "中国工商银行信用卡(6384)",
                tail4B = "6384",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Different concrete tail4 -> BLOCK
        assertFalse(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "中国工商银行储蓄卡(1111)",
                hintB = "中国工商银行储蓄卡(6384)",
                tail4B = "6384",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Wallet vs Bank -> BLOCK
        assertFalse(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "美团月付",
                hintB = "中国工商银行储蓄卡(6384)",
                tail4B = "6384",
                platform = AutomationPlatform.MEITUAN,
            ),
        )
        // Generic wrapper ("京东支付") vs Bank -> BLOCK
        assertFalse(
            WeChatAccountMatcher.sameKnownChannelOrBank(
                hintA = "京东支付",
                hintB = "工商银行储蓄卡 (6384)",
                tail4B = "6384",
                platform = AutomationPlatform.JD,
            ),
        )
    }

    @Test
    fun compoundPaymentMethodHeadingWithSpacesIsIgnoredWithoutBreakingValidChannels() {
        assertNull(
            WeChatPaymentParser.extractPaymentMethodHint(
                listOf("订单信息", "支付方式 / 期望时间", "商品费用"),
            ),
        )
        assertNull(
            WeChatPaymentParser.extractPaymentMethodHint(
                listOf("订单信息", "支付方式/期望时间等", "商品费用"),
            ),
        )
        assertEquals(
            "和包支付",
            WeChatPaymentParser.extractPaymentMethodHint(
                listOf("支付方式 和包支付"),
            ),
        )
        assertEquals(
            "招商银行储蓄卡(****)",
            WeChatPaymentParser.extractPaymentMethodHint(
                listOf("支付方式：招商银行储蓄卡(1234)"),
            ),
        )
    }

    @Test
    fun meituanCashierIntermediateOrderDetailThreeStepEnrichesWithoutPollution() {
        // Step 1: HybridCashierActivity creates initial draft with amount 24.78 and no merchant
        val cashierDraft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.meituan.android.hybridcashier.HybridCashierActivity",
                lines = listOf(
                    "支付成功",
                    "¥24.78",
                    "支付方式",
                    "中国工商银行储蓄卡(****)",
                    "完成",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2478L, cashierDraft.amountMinor)
        assertNull(cashierDraft.merchant)

        val initialPayload = AutomationDraftPayload.fromParsed("op-mt-3step", cashierDraft, 480, namespace = "MEITUAN")
            .copy(accountId = 7L)

        // Step 2: Intermediate result screen is ignored cleanly and must not alter initial draft
        val intermediateOutcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt + 1_500L,
                rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                checkoutAmountHintMinor = 2478L,
                lines = listOf(
                    "首页",
                    "支付成功",
                    "预计 18:05-18:20 送达",
                    "优先接单",
                    "商家正在备餐，骑手正在赶往商家",
                    "订单详情",
                    "白金会员",
                    "★×2",
                    "查看权益",
                    "美团外卖",
                    "领22元福利红包",
                    "外卖福利派送中",
                    "领取",
                    "锐澳微醺鸡尾酒三口",
                    "¥19.90",
                ),
            ),
        )
        assertEquals(WeChatParseOutcome.Ignored("meituan_intermediate_result"), intermediateOutcome)

        // Step 3: User taps 订单详情 -> WMOrderDetailActivity enriches merchant, dishes, and note
        val detailDraft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt + 4_000L,
                rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                checkoutAmountHintMinor = 2478L,
                lines = listOf(
                    "18:05-18:20预计送达",
                    "商家正在备餐，骑手正在赶往商家",
                    "订单信息",
                    "商品费用",
                    "喜尚杂粮煎饼（南宫店）",
                    "里脊煎饼",
                    "¥19.8",
                    "手抓饼＋烤肠",
                    "¥14.8",
                    "合计",
                    "¥24.78",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2478L, detailDraft.amountMinor)
        assertEquals("喜尚杂粮煎饼（南宫店）", detailDraft.merchant)
        assertEquals(listOf("里脊煎饼", "手抓饼＋烤肠"), detailDraft.itemNames)

        val merged = initialPayload.mergeDuplicateObservation(
            parsed = detailDraft,
            preferMoreSpecificMerchant = true,
            existingNamespace = "MEITUAN",
            incomingNamespace = "MEITUAN",
        )
        assertEquals(2478L, merged.amountMinor)
        assertEquals(7L, merged.accountId)
        assertEquals("喜尚杂粮煎饼（南宫店）", merged.merchant)
        assertEquals("喜尚杂粮煎饼（南宫店）", merged.observedMerchant)
        assertEquals("喜尚杂粮煎饼（南宫店） · 里脊煎饼、手抓饼＋烤肠", merged.note)
        assertTrue(merged.noteAutoGenerated)
    }
}
