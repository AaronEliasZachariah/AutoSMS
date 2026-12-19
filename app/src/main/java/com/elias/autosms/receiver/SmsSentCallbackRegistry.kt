package com.elias.autosms.receiver

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process callback table bridging manifest-declared [SmsSentReceiver] deliveries back to the
 * active [com.elias.autosms.worker.SmsWorker] batch awaiting radio SENT callbacks.
 */
object SmsSentCallbackRegistry {
    private val callbacks = ConcurrentHashMap<String, (partIndex: Int, resultCode: Int) -> Unit>()
    private val requestCodeSeq = AtomicInteger(1000)

    /** Returns a unique PendingIntent requestCode across recipients, parts, and runs. */
    fun nextRequestCode(): Int = (requestCodeSeq.incrementAndGet() and 0x7FFFFFFF).let { if (it == 0) 1 else it }

    fun register(token: String, callback: (partIndex: Int, resultCode: Int) -> Unit) {
        callbacks[token] = callback
    }

    fun unregister(token: String) {
        callbacks.remove(token)
    }

    /**
     * Dispatches a delivered SENT callback to its registered listener.
     * @return true if a listener was registered for [token].
     */
    fun dispatch(token: String, partIndex: Int, resultCode: Int): Boolean {
        val cb = callbacks[token] ?: return false
        cb(partIndex, resultCode)
        return true
    }
}
