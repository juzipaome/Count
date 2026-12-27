package dev.count.ledger

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

// A partially selected switch should fail both the checked and unchecked assertions.
internal val AccessibilityNodeInfo.checkedValue: Boolean?
    get() = when (AccessibilityNodeInfoCompat.wrap(this).checked) {
        AccessibilityNodeInfoCompat.CHECKED_STATE_TRUE -> true
        AccessibilityNodeInfoCompat.CHECKED_STATE_FALSE -> false
        else -> null
    }

internal val AccessibilityNodeInfo.isFullyChecked: Boolean
    get() = checkedValue == true
