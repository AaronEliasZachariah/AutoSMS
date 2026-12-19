package com.elias.autosms.data

import android.os.Parcelable
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize

@Entity(tableName = "sms_schedules")
@Parcelize
data class SmsSchedule(
        @PrimaryKey(autoGenerate = true) val id: Long = 0,
        // One or more recipients. Multiple recipients are stored as parallel lists joined
        // with RECIPIENT_SEPARATOR (see recipients() / packRecipients()); single-recipient
        // rows from 1.7 are unchanged.
        val contactName: String,
        val phoneNumber: String,
        val message: String,
        val hour: Int,
        val minute: Int,
        val frequency: String = FREQUENCY_DAILY,
        val period: Int = 1,
        val periodUnit: String = UNIT_DAYS,
        val isEnabled: Boolean = true,
        val isRecurring: Boolean = false,
        val startDate: Long = System.currentTimeMillis(),
        val createdAt: Long = System.currentTimeMillis(),
        // whether to still send if the phone was off / out of service at the scheduled time
        val sendIfMissed: Boolean = true,
        // how many minutes past the target time we're still willing to send (-1 = no limit)
        val missedCutoffMinutes: Int = DEFAULT_CUTOFF_MINUTES,
        // post a "Sent to …" notification after each automated send
        val notifyOnSend: Boolean = false,
        // When set, recipients come from this contact group, resolved at send time.
        // contactName then holds a snapshot of the group name and phoneNumber is empty.
        val groupId: Long? = null,
        // Gregorian YYYYMMDD, independent of the zone where this row is read.
        val startDay: Int? = null
) : Parcelable {

    fun localStartDate(): Long {
        val day = startDay ?: return startDate
        return java.util.GregorianCalendar().apply {
            clear()
            set(day / 10000, day / 100 % 100 - 1, day % 100)
        }.timeInMillis
    }

    /** Each recipient as (displayName, phoneNumber). Every one is sent an individual SMS. */
    fun recipients(): List<Recipient> {
        val numbers = phoneNumber.split(RECIPIENT_SEPARATOR).map { it.trim() }
        val names = contactName.split(RECIPIENT_SEPARATOR).map { it.trim() }
        return numbers.mapIndexedNotNull { i, number ->
            if (number.isEmpty()) null
            else Recipient(names.getOrNull(i)?.ifEmpty { null } ?: number, number)
        }
    }

    /** Human-readable "Mum, Dad +1" style summary for lists and notifications. */
    fun recipientSummary(): String {
        val r = recipients()
        return when (r.size) {
            0 -> contactName
            1 -> r[0].name
            2 -> "${r[0].name}, ${r[1].name}"
            else -> "${r[0].name}, ${r[1].name} +${r.size - 2}"
        }
    }

    fun isGroupSchedule(): Boolean = groupId != null

    /** Text for one recipient. `{name}` is only merged for group schedules; 1.8-style messages are sent verbatim. */
    fun messageFor(recipientName: String?): String =
            if (isGroupSchedule()) MergeTags.apply(message, recipientName) else message

    fun phoneSummary(): String = recipients().joinToString(", ") { it.number }

    // Formats the time in 12-hour format with AM/PM for UI display
    fun getFormattedTime(): String {
        val hourStr =
                when {
                    hour == 0 -> "12" // Midnight
                    hour > 12 -> "${hour - 12}" // Afternoon/evening
                    hour == 12 -> "12" // Noon
                    else -> "$hour" // Morning
                }
        val minuteStr = if (minute < 10) "0$minute" else "$minute"
        val amPm = if (hour < 12) "AM" else "PM"
        return "$hourStr:$minuteStr $amPm"
    }

    companion object {
        fun wallDay(millis: Long): Int = java.util.GregorianCalendar().run {
            timeInMillis = millis
            get(java.util.Calendar.YEAR) * 10000 + (get(java.util.Calendar.MONTH) + 1) * 100 +
                    get(java.util.Calendar.DAY_OF_MONTH)
        }

        fun testInOneMinute(number: String, text: String, now: Long): SmsSchedule {
            val at = java.util.Calendar.getInstance().apply { timeInMillis = now + 60_000L }
            return SmsSchedule(contactName = number, phoneNumber = number, message = text,
                    hour = at.get(java.util.Calendar.HOUR_OF_DAY), minute = at.get(java.util.Calendar.MINUTE),
                    startDate = at.timeInMillis, createdAt = now, notifyOnSend = true,
                    sendIfMissed = false, missedCutoffMinutes = 15)
        }


        const val FREQUENCY_HOURLY = "Hourly"
        const val FREQUENCY_DAILY = "Daily"
        const val FREQUENCY_WEEKLY = "Weekly"
        const val FREQUENCY_MONTHLY = "Monthly"
        const val FREQUENCY_YEARLY = "Yearly"
        const val FREQUENCY_CUSTOM = "Custom"
        const val UNIT_HOURS = "Hours"
        const val UNIT_DAYS = "Days"

        const val DEFAULT_CUTOFF_MINUTES = 120
        const val CUTOFF_NO_LIMIT = -1

        const val RECIPIENT_SEPARATOR = ";"

        /** Returns (contactName, phoneNumber) column values for a recipient list. */
        fun packRecipients(list: List<Recipient>): Pair<String, String> {
            val names = list.joinToString(RECIPIENT_SEPARATOR) {
                it.name.replace(RECIPIENT_SEPARATOR, ",").trim()
            }
            val numbers = list.joinToString(RECIPIENT_SEPARATOR) {
                PhoneNumbers.sanitizeForStorage(it.number)
            }
            return names to numbers
        }
    }
}

@Parcelize
data class Recipient(val name: String, val number: String) : Parcelable
