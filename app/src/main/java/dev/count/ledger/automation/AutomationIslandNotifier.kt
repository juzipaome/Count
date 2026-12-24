package dev.count.ledger.automation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import dev.count.ledger.LedgerApplication
import dev.count.ledger.MainActivity
import dev.count.ledger.R
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object AutomationIslandNotifier {
    const val CHANNEL_ID = "automation_hyper_island"
    const val CHANNEL_NAME = "自动记账超级岛 / 实时通知"

    private const val CHANNEL_DESCRIPTION = "用于显示自动识别支付草稿与快捷入账状态的小米超级岛及 Android 16 实时通知"
    private const val NOTIFICATION_ID_BASE = 0x52000000
    private const val NOTIFICATION_ID_MASK = 0x00FFFFFF
    private const val SAVED_AUTO_CANCEL_MS = 2_500L
    private const val REQUEST_CODE_OPEN_DRAFT = 1
    private const val REQUEST_CODE_LATER = 2
    private const val REQUEST_CODE_PRIMARY = 3
    private const val REQUEST_CODE_OPEN_TRANSACTION = 4
    private const val REQUEST_CODE_REVIEW = 5
    private const val REQUEST_CODE_RESOLVE_SAME = 6
    private const val EXTRA_REQUEST_PROMOTED_ONGOING_KEY = "android.requestPromotedOngoing"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val autoCancelJobs = ConcurrentHashMap<String, Job>()
    private val channelLock = Any()

    @Volatile
    private var cachedAppIcon: Icon? = null

    fun notificationIdForTask(taskId: String): Int =
        NOTIFICATION_ID_BASE or (taskId.hashCode() and NOTIFICATION_ID_MASK)

    fun notificationTagFor(ledgerInstanceId: String, taskId: String): String =
        "$ledgerInstanceId:$taskId"

    fun canPostNotifications(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        synchronized(channelLock) {
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = CHANNEL_DESCRIPTION
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun showDraft(
        context: Context,
        alert: AutomationDraftAlert,
        isUpdate: Boolean = false,
        dbGeneration: Long = -1L,
        ledgerInstanceId: String? = null,
    ): Boolean {
        val appContext = context.applicationContext ?: context
        val app = appContext as? LedgerApplication
        val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: app?.currentLedgerInstanceId?.takeIf { it.isNotBlank() }
            ?: return false
        if (app != null && (app.currentLedgerInstanceId != effectiveLedgerId ||
                (dbGeneration >= 0L && app.databaseGeneration.value != dbGeneration))
        ) {
            return false
        }
        if (!canPostNotifications(appContext)) return false
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(appContext)
        val notificationTag = notificationTagFor(effectiveLedgerId, alert.taskId)
        cancelPendingAutoHide(notificationTag)

        val contentIntent = PendingIntent.getActivity(
            appContext,
            requestCodeFor(effectiveLedgerId, alert.taskId, REQUEST_CODE_OPEN_DRAFT),
            createOpenDraftIntent(appContext, alert.taskId, effectiveLedgerId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val laterIntent = if (alert.isSuspectedDuplicate) {
            PendingIntent.getBroadcast(
                appContext,
                requestCodeFor(effectiveLedgerId, alert.taskId, REQUEST_CODE_RESOLVE_SAME),
                createResolveSameIntent(appContext, alert.taskId, effectiveLedgerId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getBroadcast(
                appContext,
                requestCodeFor(effectiveLedgerId, alert.taskId, REQUEST_CODE_LATER),
                createLaterIntent(appContext, alert.taskId, effectiveLedgerId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val primaryActionKey = if (alert.canQuickConfirm) {
            HyperIslandPayloadBuilder.ACTION_KEY_PRIMARY
        } else {
            HyperIslandPayloadBuilder.ACTION_KEY_REVIEW
        }
        val primaryIntent = if (alert.canQuickConfirm) {
            PendingIntent.getBroadcast(
                appContext,
                requestCodeFor(effectiveLedgerId, alert.taskId, REQUEST_CODE_PRIMARY),
                createQuickConfirmIntent(appContext, alert.taskId, effectiveLedgerId).apply {
                    // Distinct immutable actions prevent a queued tap from accepting a newer notification.
                    identifier = alert.taskVersion.toString()
                    putExtra(AutomationAlertActionReceiver.EXTRA_CONFIRMATION, alert.confirmationFields())
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getActivity(
                appContext,
                requestCodeFor(effectiveLedgerId, alert.taskId, REQUEST_CODE_REVIEW),
                createOpenDraftIntent(appContext, alert.taskId, effectiveLedgerId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val transparentIcon = Icon.createWithResource(
            appContext,
            android.R.drawable.screen_background_light_transparent,
        )
        val laterTitle = if (alert.isSuspectedDuplicate) "是同一笔" else "忽略"
        val laterAction = Notification.Action.Builder(transparentIcon, laterTitle, laterIntent).build()
        val primaryTitle = when {
            alert.isSuspectedDuplicate -> "去核对"
            alert.canQuickConfirm -> "直接入账"
            else -> "去核对入账"
        }
        val primaryAction = Notification.Action.Builder(transparentIcon, primaryTitle, primaryIntent).build()

        val accentColor = ContextCompat.getColor(appContext, R.color.notification_accent)
        val notificationBuilder = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ledger_stat)
            .setColor(accentColor)
            .setContentTitle(alert.focusTitle())
            .setContentText(alert.focusContent())
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(isUpdate)
            .setCategory(Notification.CATEGORY_EVENT)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(laterAction)
            .addAction(primaryAction)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            notificationBuilder
                .setOngoing(true)
                .setShortCriticalText(alert.liveUpdateShortCriticalText())
            if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
                notificationBuilder.setRequestPromotedOngoing(true)
            } else {
                notificationBuilder.addExtras(
                    Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING_KEY, true) },
                )
            }
        }

        val notification = notificationBuilder.build()

        val picsBundle = buildPicsBundle(appContext)
        val actionsBundle = Bundle().apply {
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_LATER, laterAction)
            putParcelable(primaryActionKey, primaryAction)
        }
        notification.extras.apply {
            putBundle(HyperIslandPayloadBuilder.EXTRA_FOCUS_PICS, picsBundle)
            putBundle(HyperIslandPayloadBuilder.EXTRA_FOCUS_ACTIONS, actionsBundle)
            // HyperOS V3/V4 reads flattened top-level action extras for textButton actions.
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_LATER, laterAction)
            putParcelable(primaryActionKey, primaryAction)
            putString(
                HyperIslandPayloadBuilder.EXTRA_FOCUS_PARAM,
                HyperIslandPayloadBuilder.buildDraftFocusParamJson(alert, isUpdate = isUpdate),
            )
        }

        return runCatching {
            nm.notify(notificationTag, notificationIdForTask(alert.taskId), notification)
        }.isSuccess
    }

    fun showSavedConfirmation(
        context: Context,
        taskId: String,
        transactionId: Long,
        alert: AutomationDraftAlert,
        ledgerInstanceId: String? = null,
    ) {
        val appContext = context.applicationContext ?: context
        val app = appContext as? LedgerApplication
        val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: app?.currentLedgerInstanceId?.takeIf { it.isNotBlank() }
            ?: return
        if (app != null && app.currentLedgerInstanceId != effectiveLedgerId) return
        if (!canPostNotifications(appContext)) return
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(appContext)
        val notificationTag = notificationTagFor(effectiveLedgerId, taskId)
        cancelPendingAutoHide(notificationTag)

        val detailIntent = PendingIntent.getActivity(
            appContext,
            requestCodeFor(effectiveLedgerId, taskId, REQUEST_CODE_OPEN_TRANSACTION),
            openTransactionIntent(appContext, taskId, transactionId, effectiveLedgerId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val accentColor = ContextCompat.getColor(appContext, R.color.notification_accent)
        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ledger_stat)
            .setColor(accentColor)
            .setContentTitle(alert.savedFocusTitle())
            .setContentText(alert.savedFocusContent())
            .setContentIntent(detailIntent)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(SAVED_AUTO_CANCEL_MS)
            .setCategory(Notification.CATEGORY_EVENT)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()

        notification.extras.apply {
            putBundle(HyperIslandPayloadBuilder.EXTRA_FOCUS_PICS, buildPicsBundle(appContext))
            putString(
                HyperIslandPayloadBuilder.EXTRA_FOCUS_PARAM,
                HyperIslandPayloadBuilder.buildSavedFocusParamJson(alert),
            )
        }

        val posted = runCatching {
            nm.notify(notificationTag, notificationIdForTask(taskId), notification)
        }.isSuccess
        if (!posted) return

        val job = scope.launch {
            delay(SAVED_AUTO_CANCEL_MS)
            autoCancelJobs.remove(notificationTag)
            runCatching { nm.cancel(notificationTag, notificationIdForTask(taskId)) }
        }
        autoCancelJobs.put(notificationTag, job)?.cancel()
    }

    fun showNeedsReview(
        context: Context,
        taskId: String,
        reason: String,
        alert: AutomationDraftAlert? = null,
        ledgerInstanceId: String? = null,
    ): Boolean {
        val appContext = context.applicationContext ?: context
        val app = appContext as? LedgerApplication
        val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: app?.currentLedgerInstanceId?.takeIf { it.isNotBlank() }
            ?: return false
        if (app != null && app.currentLedgerInstanceId != effectiveLedgerId) return false
        if (!canPostNotifications(appContext)) return false
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(appContext)
        val notificationTag = notificationTagFor(effectiveLedgerId, taskId)
        cancelPendingAutoHide(notificationTag)

        val openDraftPendingIntent = PendingIntent.getActivity(
            appContext,
            requestCodeFor(effectiveLedgerId, taskId, REQUEST_CODE_OPEN_DRAFT),
            createOpenDraftIntent(appContext, taskId, effectiveLedgerId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val laterIntent = PendingIntent.getBroadcast(
            appContext,
            requestCodeFor(effectiveLedgerId, taskId, REQUEST_CODE_LATER),
            createLaterIntent(appContext, taskId, effectiveLedgerId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val primaryReviewPendingIntent = PendingIntent.getActivity(
            appContext,
            requestCodeFor(effectiveLedgerId, taskId, REQUEST_CODE_REVIEW),
            createOpenDraftIntent(appContext, taskId, effectiveLedgerId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val transparentIcon = Icon.createWithResource(
            appContext,
            android.R.drawable.screen_background_light_transparent,
        )
        val laterAction = Notification.Action.Builder(transparentIcon, "忽略", laterIntent).build()
        val primaryAction = Notification.Action.Builder(transparentIcon, "去核对入账", primaryReviewPendingIntent).build()

        val focusTitle = alert?.focusTitle() ?: "自动记账草稿待核对"
        val focusContent = reason.trim().ifEmpty { "请点击打开核对页确认入账" }

        val accentColor = ContextCompat.getColor(appContext, R.color.notification_accent)
        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ledger_stat)
            .setColor(accentColor)
            .setContentTitle(focusTitle)
            .setContentText(focusContent)
            .setContentIntent(openDraftPendingIntent)
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_EVENT)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(laterAction)
            .addAction(primaryAction)
            .build()

        val picsBundle = buildPicsBundle(appContext)
        val actionsBundle = Bundle().apply {
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_LATER, laterAction)
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_REVIEW, primaryAction)
        }
        notification.extras.apply {
            putBundle(HyperIslandPayloadBuilder.EXTRA_FOCUS_PICS, picsBundle)
            putBundle(HyperIslandPayloadBuilder.EXTRA_FOCUS_ACTIONS, actionsBundle)
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_LATER, laterAction)
            putParcelable(HyperIslandPayloadBuilder.ACTION_KEY_REVIEW, primaryAction)
            putString(
                HyperIslandPayloadBuilder.EXTRA_FOCUS_PARAM,
                HyperIslandPayloadBuilder.buildNeedsReviewFocusParamJson(alert, focusContent),
            )
        }

        return runCatching {
            nm.notify(notificationTag, notificationIdForTask(taskId), notification)
        }.isSuccess
    }

    fun cancelForTask(
        context: Context,
        taskId: String,
        ledgerInstanceId: String? = null,
    ) {
        val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val notificationTag = notificationTagFor(effectiveLedgerId, taskId)
        cancelPendingAutoHide(notificationTag)
        val appContext = context.applicationContext ?: context
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(notificationTag, notificationIdForTask(taskId)) }
    }

    private fun cancelPendingAutoHide(notificationTag: String) {
        autoCancelJobs.remove(notificationTag)?.cancel()
    }

    private fun requestCodeFor(ledgerInstanceId: String, taskId: String, slot: Int): Int =
        ((ledgerInstanceId.hashCode() * 31 + taskId.hashCode()) * 31) xor slot

    internal fun buildActionUri(slot: String, ledgerInstanceId: String, taskId: String): Uri =
        Uri.Builder()
            .scheme("count-automation")
            .authority(slot)
            .appendPath(ledgerInstanceId)
            .appendPath(taskId)
            .build()

    internal fun createQuickConfirmIntent(
        context: Context,
        taskId: String,
        ledgerInstanceId: String,
    ): Intent =
        Intent(context, AutomationAlertActionReceiver::class.java).apply {
            action = AutomationAlertActionReceiver.ACTION_QUICK_CONFIRM
            data = buildActionUri("quick_confirm", ledgerInstanceId, taskId)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(AutomationAlertActionReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
        }

    internal fun createLaterIntent(
        context: Context,
        taskId: String,
        ledgerInstanceId: String,
    ): Intent =
        Intent(context, AutomationAlertActionReceiver::class.java).apply {
            action = AutomationAlertActionReceiver.ACTION_LATER
            data = buildActionUri("later", ledgerInstanceId, taskId)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(AutomationAlertActionReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
        }

    internal fun createResolveSameIntent(
        context: Context,
        taskId: String,
        ledgerInstanceId: String,
    ): Intent =
        Intent(context, AutomationAlertActionReceiver::class.java).apply {
            action = AutomationAlertActionReceiver.ACTION_RESOLVE_SAME
            data = buildActionUri("resolve_same", ledgerInstanceId, taskId)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(AutomationAlertActionReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
        }

    internal fun createOpenDraftIntent(
        context: Context,
        taskId: String,
        ledgerInstanceId: String,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            data = buildActionUri("open_draft", ledgerInstanceId, taskId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AutomationOverlayController.EXTRA_OPEN_DRAFT_TASK_ID, taskId)
            if (ledgerInstanceId.isNotEmpty()) {
                putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
            }
        }

    private fun openTransactionIntent(
        context: Context,
        taskId: String,
        transactionId: Long,
        ledgerInstanceId: String,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            data = buildActionUri("open_transaction", ledgerInstanceId, "$taskId:$transactionId")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AutomationOverlayController.EXTRA_OPEN_TRANSACTION_ID, transactionId)
            putExtra(AutomationOverlayController.EXTRA_CANCEL_ISLAND_TASK_ID, taskId)
            if (ledgerInstanceId.isNotEmpty()) {
                putExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
            }
        }

    private fun buildPicsBundle(context: Context): Bundle {
        val icon = resolveAppIcon(context)
        return Bundle().apply {
            putParcelable(HyperIslandPayloadBuilder.PIC_KEY_ISLAND, icon)
            putParcelable(HyperIslandPayloadBuilder.PIC_KEY_FOCUS, icon)
            putParcelable(HyperIslandPayloadBuilder.PIC_KEY_AOD, icon)
        }
    }

    private fun resolveAppIcon(context: Context): Icon {
        cachedAppIcon?.let { return it }
        val sizePx = 128
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_ledger)
        val icon = if (drawable != null) {
            val bitmap = createBitmap(sizePx, sizePx)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            Icon.createWithBitmap(bitmap)
        } else {
            Icon.createWithResource(context, R.drawable.ic_ledger)
        }
        cachedAppIcon = icon
        return icon
    }
}
