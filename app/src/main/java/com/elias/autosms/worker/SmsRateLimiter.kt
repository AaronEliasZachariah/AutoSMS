package com.elias.autosms.worker

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RateLimitEntry(val timestampMs: Long, val parts: Int)

/**
 * Pure Kotlin rolling-window SMS rate limiter.
 * Serialises concurrent callers via [mutex] and persists timestamps/part counts through
 * [loadEntries]/[saveEntries] so the budget survives receiver -> worker hops.
 */
class SmsRateLimiterEngine(
        private val loadEntries: () -> List<RateLimitEntry>,
        private val saveEntries: (List<RateLimitEntry>) -> Unit,
        private val maxPartsPerWindow: Int = BatchSmsSender.DEFAULT_MAX_PARTS_PER_WINDOW,
        private val windowMs: Long = BatchSmsSender.DEFAULT_RATE_LIMIT_WINDOW_MS,
        private val clockMs: () -> Long = { System.currentTimeMillis() },
        private val sleepMs: suspend (Long) -> Unit = { delay(it) },
        private val mutex: Mutex = Mutex()
) {
    private val safeMax = maxPartsPerWindow.coerceAtLeast(1)

    private fun prune(entries: List<RateLimitEntry>, now: Long): List<RateLimitEntry> =
            entries
                    .filter { it.parts > 0 && now - it.timestampMs < windowMs && it.timestampMs <= now + windowMs }
                    .sortedBy { it.timestampMs }

    suspend fun wouldWait(parts: Int): Boolean =
            mutex.withLock {
                if (windowMs <= 0L) return@withLock false
                val now = clockMs()
                val active = prune(loadEntries(), now)
                val used = active.sumOf { it.parts }
                used > 0 && used + parts.coerceAtLeast(1) > safeMax
            }

    /**
     * Waits until [parts] fit within the rolling window, then records them immediately.
     * @return true if the caller had to wait for an earlier window slot to expire.
     */
    suspend fun acquire(parts: Int): Boolean =
            mutex.withLock {
                val safeParts = parts.coerceAtLeast(1)
                if (windowMs <= 0L) return@withLock false
                var waited = false
                while (true) {
                    val now = clockMs()
                    val active = prune(loadEntries(), now)
                    val used = active.sumOf { it.parts }
                    if (used > 0 && used + safeParts > safeMax) {
                        val waitMs = (active.first().timestampMs + windowMs - now).coerceAtLeast(1L)
                        waited = true
                        sleepMs(waitMs)
                    } else {
                        saveEntries(active + RateLimitEntry(now, safeParts))
                        return@withLock waited
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                waited
            }

    companion object {
        fun encode(entries: List<RateLimitEntry>): String =
                entries.joinToString(",") { "${it.timestampMs}:${it.parts}" }

        fun decode(raw: String?): List<RateLimitEntry> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',').mapNotNull { token ->
                val pair = token.trim().split(':', limit = 2)
                if (pair.size != 2) return@mapNotNull null
                val ts = pair[0].toLongOrNull() ?: return@mapNotNull null
                val parts = pair[1].toIntOrNull() ?: return@mapNotNull null
                if (parts <= 0) null else RateLimitEntry(ts, parts)
            }
        }
    }
}

/**
 * Process-wide SMS rate limiter shared across batch sends, direct receiver sends, and test SMS.
 * Persists rolling-window history in SharedPreferences with commit() so receiver -> worker hops
 * share the same budget.
 */
object SmsRateLimiter {
    private const val PREFS_NAME = "sms_rate_limiter"
    private const val KEY_WINDOW_ENTRIES = "window_entries"
    private val processMutex = Mutex()

    private fun engineFor(context: Context): SmsRateLimiterEngine {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SmsRateLimiterEngine(
                loadEntries = { SmsRateLimiterEngine.decode(prefs.getString(KEY_WINDOW_ENTRIES, null)) },
                saveEntries = { entries ->
                    prefs.edit(commit = true) {
                        putString(KEY_WINDOW_ENTRIES, SmsRateLimiterEngine.encode(entries))
                    }
                },
                mutex = processMutex
        )
    }

    suspend fun wouldWait(context: Context, parts: Int): Boolean =
            engineFor(context).wouldWait(parts)

    suspend fun acquire(context: Context, parts: Int): Boolean =
            engineFor(context).acquire(parts)
}
