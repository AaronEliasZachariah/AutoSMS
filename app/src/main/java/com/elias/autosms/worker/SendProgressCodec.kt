package com.elias.autosms.worker

import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule

data class FinalBatchTally(
        val confirmedSent: List<Recipient>,
        val unconfirmed: List<Recipient>,
        val failed: List<Recipient>
)

/**
 * Pure Kotlin codec and reconciler for per-run send progress persisted across retries,
 * chunked worker runs, and app updates.
 */
object SendProgressCodec {

    /**
     * Canonical comparison key for progress tracking so legacy 1.9.2 raw numbers
     * (e.g. "0412 345 678") match sanitised or international equivalents without double-sending.
     */
    fun recipientKey(number: String, countryIso: String?): String {
        val dedupe = PhoneNumbers.dedupeKey(number, countryIso)
        return if (dedupe.isNotEmpty()) dedupe else PhoneNumbers.sanitize(number) ?: number.trim()
    }

    fun decode(raw: String?, sendRunId: String, countryIso: String?): Set<String> {
        if (raw.isNullOrEmpty()) return emptySet()
        val parts = raw.split("|", limit = 2)
        if (parts.size != 2 || parts[0] != sendRunId) return emptySet()
        return parts[1]
                .split(SmsSchedule.RECIPIENT_SEPARATOR)
                .filter { it.isNotEmpty() }
                .map { recipientKey(it, countryIso) }
                .filter { it.isNotEmpty() }
                .toSet()
    }

    fun encode(sendRunId: String, keys: Set<String>): String =
            sendRunId + "|" + keys.joinToString(SmsSchedule.RECIPIENT_SEPARATOR)

    /**
     * Combines earlier-attempt persisted state with the current attempt's outcome so
     * timed-out ("unconfirmed") and terminally failed recipients never flip to "sent"
     * on a subsequent retry or chunk run.
     */
    fun reconcileFinal(
            recipients: List<Recipient>,
            countryIso: String?,
            alreadySentKeys: Set<String>,
            storedUnconfirmedKeys: Set<String>,
            storedFailedKeys: Set<String>,
            batchSent: List<Recipient>,
            batchTimedOut: List<Recipient>,
            batchFailed: List<Recipient>
    ): FinalBatchTally {
        val allUnconfirmedKeys =
                storedUnconfirmedKeys + batchTimedOut.map { recipientKey(it.number, countryIso) }
        val allFailedKeys =
                storedFailedKeys + batchFailed.map { recipientKey(it.number, countryIso) }
        val batchSentKeys = batchSent.map { recipientKey(it.number, countryIso) }.toSet()

        val unconfirmed = recipients.filter { recipientKey(it.number, countryIso) in allUnconfirmedKeys }
        val failed =
                recipients.filter {
                    val key = recipientKey(it.number, countryIso)
                    key in allFailedKeys && key !in allUnconfirmedKeys
                }
        val confirmedSent =
                recipients.filter {
                    val key = recipientKey(it.number, countryIso)
                    (key in alreadySentKeys || key in batchSentKeys) &&
                            key !in allUnconfirmedKeys &&
                            key !in allFailedKeys
                }
        return FinalBatchTally(
                confirmedSent = confirmedSent,
                unconfirmed = unconfirmed,
                failed = failed
        )
    }
}
