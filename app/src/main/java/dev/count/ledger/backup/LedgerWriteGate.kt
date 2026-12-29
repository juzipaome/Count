package dev.count.ledger.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates normal ledger writes against exclusive backup restore database swaps.
 */
class LedgerWriteGate {
    private val lock = Any()
    private val restoreMutex = Mutex()
    private val _isRestoreBlockingFlow = MutableStateFlow(false)
    val isRestoreBlockingFlow: StateFlow<Boolean> = _isRestoreBlockingFlow.asStateFlow()

    @Volatile
    var isRestoreBlocking: Boolean = false
        private set

    private var activeWrites: Int = 0
    private var drainWaiter: CompletableDeferred<Unit>? = null

    fun tryEnterWrite(): Boolean {
        synchronized(lock) {
            if (isRestoreBlocking) return false
            activeWrites += 1
            return true
        }
    }

    fun exitWrite() {
        val toComplete: CompletableDeferred<Unit>?
        synchronized(lock) {
            if (activeWrites > 0) {
                activeWrites -= 1
            }
            toComplete = if (isRestoreBlocking && activeWrites == 0) {
                drainWaiter.also { drainWaiter = null }
            } else {
                null
            }
        }
        toComplete?.complete(Unit)
    }

    suspend fun <T> withWriteAccess(block: suspend () -> T): T {
        if (!tryEnterWrite()) {
            throw IllegalStateException("正在恢复账本备份，请稍后再试")
        }
        return try {
            block()
        } finally {
            exitWrite()
        }
    }

    suspend fun <T> withExclusiveRestore(block: suspend () -> T): T = restoreMutex.withLock {
        val waiter: CompletableDeferred<Unit>?
        synchronized(lock) {
            isRestoreBlocking = true
            _isRestoreBlockingFlow.value = true
            waiter = if (activeWrites == 0) {
                null
            } else {
                CompletableDeferred<Unit>().also { drainWaiter = it }
            }
        }
        try {
            waiter?.await()
            block()
        } finally {
            val remaining: CompletableDeferred<Unit>?
            synchronized(lock) {
                isRestoreBlocking = false
                _isRestoreBlockingFlow.value = false
                remaining = drainWaiter
                drainWaiter = null
            }
            remaining?.complete(Unit)
        }
    }
}
