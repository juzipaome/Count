package dev.count.ledger.automation

enum class AutomationAlertMode(
    val storageValue: String,
    val label: String,
) {
    OVERLAY("OVERLAY", "悬浮窗"),
    HYPER_ISLAND("HYPER_ISLAND", "超级岛 / 实时通知"),
    NONE("NONE", "仅存草稿不弹窗"),
    ;

    companion object {
        fun fromStorage(raw: String?): AutomationAlertMode {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return OVERLAY
            if (normalized.equals("LIVE_UPDATE", ignoreCase = true)) return HYPER_ISLAND
            return entries.firstOrNull { it.storageValue.equals(normalized, ignoreCase = true) } ?: OVERLAY
        }
    }
}
