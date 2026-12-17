package dev.count.ledger.automation

object HyperIslandPayloadBuilder {
    const val EXTRA_FOCUS_PARAM = "miui.focus.param"
    const val EXTRA_FOCUS_PICS = "miui.focus.pics"
    const val EXTRA_FOCUS_ACTIONS = "miui.focus.actions"

    const val PIC_KEY_ISLAND = "miui.focus.pic_count_island"
    const val PIC_KEY_FOCUS = "miui.focus.pic_count_focus"
    const val PIC_KEY_AOD = "miui.focus.pic_count_aod"

    const val ACTION_KEY_LATER = "miui.focus.action_count_later"
    const val ACTION_KEY_PRIMARY = "miui.focus.action_count_primary"
    const val ACTION_KEY_REVIEW = "miui.focus.action_count_review"

    private const val BUSINESS_NAME = "count_auto_ledger"
    private const val DRAFT_ISLAND_TIMEOUT_SECS = Int.MAX_VALUE
    private const val SAVED_ISLAND_TIMEOUT_SECS = 3

    private const val LATER_BG_LIGHT = "#EEF1F6"
    private const val LATER_BG_DARK = "#383C42"
    private const val LATER_TITLE_LIGHT = "#47505E"
    private const val LATER_TITLE_DARK = "#D8DCE4"
    private const val PRIMARY_BG_LIGHT = "#245EDB"
    private const val PRIMARY_BG_DARK = "#2E6BE6"
    private const val PRIMARY_TITLE_LIGHT = "#FFFFFF"
    private const val PRIMARY_TITLE_DARK = "#FFFFFF"

    fun buildDraftFocusParamJson(alert: AutomationDraftAlert, isUpdate: Boolean = false): String {
        val secondaryButtonTitle = if (alert.isSuspectedDuplicate) "是同一笔" else "忽略"
        val primaryButtonTitle = when {
            alert.isSuspectedDuplicate -> "去核对"
            alert.canQuickConfirm -> "直接入账"
            else -> "去核对入账"
        }
        val primaryActionKey = if (alert.canQuickConfirm) ACTION_KEY_PRIMARY else ACTION_KEY_REVIEW
        return buildFocusJson(
            ticker = alert.focusTitle(),
            focusTitle = alert.focusTitle(),
            focusContent = alert.focusContent(),
            islandLeftText = alert.bigIslandLeftText(),
            islandRightText = alert.bigIslandRightText(),
            highlightColorHex = alert.islandHighlightColorHex(),
            islandFirstFloat = !isUpdate,
            islandTimeoutSecs = DRAFT_ISLAND_TIMEOUT_SECS,
            secondaryButtonTitle = secondaryButtonTitle,
            primaryButtonTitle = primaryButtonTitle,
            primaryActionKey = primaryActionKey,
        )
    }

    fun buildSavedFocusParamJson(alert: AutomationDraftAlert): String = buildFocusJson(
        ticker = alert.savedFocusTitle(),
        focusTitle = alert.savedFocusTitle(),
        focusContent = alert.savedFocusContent(),
        islandLeftText = "已入账",
        islandRightText = alert.bigIslandRightText(),
        highlightColorHex = alert.islandHighlightColorHex(),
        islandFirstFloat = true,
        islandTimeoutSecs = SAVED_ISLAND_TIMEOUT_SECS,
        primaryButtonTitle = null,
        primaryActionKey = null,
    )

    fun buildNeedsReviewFocusParamJson(alert: AutomationDraftAlert?, reason: String): String {
        val focusTitle = alert?.focusTitle() ?: "自动记账草稿待核对"
        val focusContent = reason.trim().ifEmpty { "请点击打开核对页确认入账" }
        return buildFocusJson(
            ticker = focusTitle,
            focusTitle = focusTitle,
            focusContent = focusContent,
            islandLeftText = alert?.bigIslandLeftText() ?: "待核对",
            islandRightText = "需核对",
            highlightColorHex = "#F5A642",
            islandFirstFloat = true,
            islandTimeoutSecs = DRAFT_ISLAND_TIMEOUT_SECS,
            primaryButtonTitle = "去核对入账",
            primaryActionKey = ACTION_KEY_REVIEW,
        )
    }

    private fun buildFocusJson(
        ticker: String,
        focusTitle: String,
        focusContent: String,
        islandLeftText: String,
        islandRightText: String,
        highlightColorHex: String,
        islandFirstFloat: Boolean,
        islandTimeoutSecs: Int,
        secondaryButtonTitle: String = "忽略",
        primaryButtonTitle: String?,
        primaryActionKey: String?,
    ): String {
        val sb = StringBuilder(768)
        jsonObject(sb) {
            objProp("param_v2") {
                intProp("protocol", 3)
                strProp("business", BUSINESS_NAME)
                boolProp("updatable", true)
                strProp("ticker", ticker)
                boolProp("enableFloat", true)
                boolProp("isShowNotification", true)
                boolProp("islandFirstFloat", islandFirstFloat)
                strProp("aodTitle", focusTitle)
                strProp("aodPic", PIC_KEY_AOD)

                objProp("iconTextInfo") {
                    objProp("animIconInfo") {
                        intProp("type", 0)
                        strProp("src", PIC_KEY_FOCUS)
                        boolProp("loop", false)
                        boolProp("autoplay", false)
                    }
                    strProp("title", focusTitle)
                    strProp("content", focusContent)
                }

                objProp("param_island") {
                    intProp("islandProperty", 1)
                    intProp("islandPriority", 2)
                    intProp("islandTimeout", islandTimeoutSecs)
                    boolProp("islandOrder", false)
                    boolProp("dismissIsland", false)
                    boolProp("maxSize", false)
                    boolProp("needCloseAnimation", true)
                    strProp("highlightColor", highlightColorHex)
                    objProp("bigIslandArea") {
                        objProp("imageTextInfoLeft") {
                            intProp("type", 1)
                            objProp("picInfo") {
                                intProp("type", 1)
                                strProp("pic", PIC_KEY_ISLAND)
                            }
                            objProp("textInfo") {
                                strProp("title", islandLeftText)
                                boolProp("showHighlightColor", false)
                                boolProp("narrowFont", false)
                            }
                        }
                        objProp("imageTextInfoRight") {
                            intProp("type", 2)
                            objProp("textInfo") {
                                strProp("title", islandRightText)
                                boolProp("showHighlightColor", true)
                                boolProp("narrowFont", false)
                            }
                        }
                    }
                    objProp("smallIslandArea") {
                        objProp("picInfo") {
                            intProp("type", 1)
                            strProp("pic", PIC_KEY_ISLAND)
                        }
                    }
                }

                if (primaryButtonTitle != null && primaryActionKey != null) {
                    arrayProp("textButton") {
                        itemObj {
                            intProp("type", 1)
                            strProp("actionTitle", secondaryButtonTitle)
                            strProp("actionBgColor", LATER_BG_LIGHT)
                            strProp("actionBgColorDark", LATER_BG_DARK)
                            strProp("actionTitleColor", LATER_TITLE_LIGHT)
                            strProp("actionTitleColorDark", LATER_TITLE_DARK)
                            // HyperOS V3/V4 requires the top-level action key without actionIntent/actionIntentType.
                            strProp("action", ACTION_KEY_LATER)
                        }
                        itemObj {
                            intProp("type", 1)
                            strProp("actionTitle", primaryButtonTitle)
                            strProp("actionBgColor", PRIMARY_BG_LIGHT)
                            strProp("actionBgColorDark", PRIMARY_BG_DARK)
                            strProp("actionTitleColor", PRIMARY_TITLE_LIGHT)
                            strProp("actionTitleColorDark", PRIMARY_TITLE_DARK)
                            strProp("action", primaryActionKey)
                        }
                    }
                }
            }
            boolProp("isShowNotification", true)
        }
        return sb.toString()
    }

    private inline fun jsonObject(sb: StringBuilder, block: JsonObjectWriter.() -> Unit) {
        sb.append('{')
        JsonObjectWriter(sb).block()
        sb.append('}')
    }

    private class JsonObjectWriter(private val sb: StringBuilder) {
        private var first = true

        private fun keyPrefix(key: String) {
            if (!first) sb.append(',')
            first = false
            appendJsonStringValue(sb, key)
            sb.append(':')
        }

        fun strProp(key: String, value: String) {
            keyPrefix(key)
            appendJsonStringValue(sb, value)
        }

        fun intProp(key: String, value: Int) {
            keyPrefix(key)
            sb.append(value)
        }

        fun boolProp(key: String, value: Boolean) {
            keyPrefix(key)
            sb.append(value)
        }

        inline fun objProp(key: String, block: JsonObjectWriter.() -> Unit) {
            keyPrefix(key)
            sb.append('{')
            JsonObjectWriter(sb).block()
            sb.append('}')
        }

        inline fun arrayProp(key: String, block: JsonArrayWriter.() -> Unit) {
            keyPrefix(key)
            sb.append('[')
            JsonArrayWriter(sb).block()
            sb.append(']')
        }
    }

    private class JsonArrayWriter(private val sb: StringBuilder) {
        private var first = true

        inline fun itemObj(block: JsonObjectWriter.() -> Unit) {
            if (!first) sb.append(',')
            first = false
            sb.append('{')
            JsonObjectWriter(sb).block()
            sb.append('}')
        }
    }
}
