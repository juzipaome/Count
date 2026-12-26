package dev.count.ledger

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class RecurringWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as LedgerApplication
        val instance = inputData.getString("ledger") ?: return Result.failure()
        return try {
            app.writeGate.withWriteAccess {
                val repository = app.openRepositoryResult().getOrThrow()
                if (instance == app.currentLedgerInstanceId) repository.recurring.checkDue()
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "recurring-ledger"

        fun schedule(context: Context, instance: String, active: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!active) {
                work.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<RecurringWorker>(6, TimeUnit.HOURS)
                .setInputData(workDataOf("ledger" to instance))
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
