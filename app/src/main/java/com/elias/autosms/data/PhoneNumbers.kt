package com.elias.autosms.data

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Pure Kotlin phone number sanitising and libphonenumber-free country-aware deduplication.
 */
object PhoneNumbers {
    private const val MIN_DIGITS = 3
    private const val MIN_SPLIT_DIGITS = 6

    private data class CountryRule(
            val callingCode: String,
            val trunkPrefix: String = "",
            val iddPrefix: String = "",
            val nationalLengths: IntRange = 9..10
    )

    private val COUNTRY_RULES: Map<String, CountryRule> = mapOf(
            // Trunk "0"
            "AU" to CountryRule("61", "0", "0011", 9..9),
            "NZ" to CountryRule("64", "0", nationalLengths = 8..9),
            "GB" to CountryRule("44", "0", nationalLengths = 10..10),
            "IE" to CountryRule("353", "0"),
            "DE" to CountryRule("49", "0", nationalLengths = 10..11),
            "FR" to CountryRule("33", "0", nationalLengths = 9..9),
            "NL" to CountryRule("31", "0", nationalLengths = 9..9),
            "BE" to CountryRule("32", "0", nationalLengths = 9..9),
            "CH" to CountryRule("41", "0", nationalLengths = 9..9),
            "AT" to CountryRule("43", "0"),
            "SE" to CountryRule("46", "0"),
            "FI" to CountryRule("358", "0"),
            "RO" to CountryRule("40", "0"),
            "HR" to CountryRule("385", "0"),
            "SI" to CountryRule("386", "0"),
            "SK" to CountryRule("421", "0"),
            "BG" to CountryRule("359", "0"),
            "RS" to CountryRule("381", "0"),
            "UA" to CountryRule("380", "0"),
            "TR" to CountryRule("90", "0", nationalLengths = 10..10),
            "IL" to CountryRule("972", "0"),
            "EG" to CountryRule("20", "0", nationalLengths = 10..10),
            "ZA" to CountryRule("27", "0", nationalLengths = 9..9),
            "NG" to CountryRule("234", "0"),
            "KE" to CountryRule("254", "0"),
            "GH" to CountryRule("233", "0"),
            "MA" to CountryRule("212", "0"),
            "SA" to CountryRule("966", "0", nationalLengths = 9..9),
            "AE" to CountryRule("971", "0", nationalLengths = 9..9),
            "PK" to CountryRule("92", "0", nationalLengths = 10..10),
            "IN" to CountryRule("91", "0", nationalLengths = 10..10),
            "BD" to CountryRule("880", "0"),
            "LK" to CountryRule("94", "0"),
            "ID" to CountryRule("62", "0", nationalLengths = 9..11),
            "MY" to CountryRule("60", "0"),
            "TH" to CountryRule("66", "0", nationalLengths = 9..9),
            "VN" to CountryRule("84", "0"),
            "PH" to CountryRule("63", "0", nationalLengths = 10..10),
            "JP" to CountryRule("81", "0"),
            "KR" to CountryRule("82", "0"),
            "TW" to CountryRule("886", "0"),
            "CN" to CountryRule("86", "0", nationalLengths = 11..11),
            "BR" to CountryRule("55", "0", nationalLengths = 10..11),
            "AR" to CountryRule("54", "0"),
            "CO" to CountryRule("57", "0"),
            "PE" to CountryRule("51", "0"),
            "VE" to CountryRule("58", "0"),
            "CL" to CountryRule("56", "0"),
            // Trunk "1" (NANP)
            "US" to CountryRule("1", "1", "011", 10..10),
            "CA" to CountryRule("1", "1", "011", 10..10),
            "PR" to CountryRule("1", "1", "011", 10..10),
            // Trunk "8" / "06"
            "RU" to CountryRule("7", "8", nationalLengths = 10..10),
            "KZ" to CountryRule("7", "8", nationalLengths = 10..10),
            "HU" to CountryRule("36", "06"),
            // Closed / no trunk
            "ES" to CountryRule("34", nationalLengths = 9..9),
            "IT" to CountryRule("39", nationalLengths = 9..10),
            "PT" to CountryRule("351", nationalLengths = 9..9),
            "GR" to CountryRule("30"),
            "PL" to CountryRule("48", nationalLengths = 9..9),
            "CZ" to CountryRule("420"),
            "DK" to CountryRule("45", nationalLengths = 8..8),
            "NO" to CountryRule("47", nationalLengths = 8..8),
            "SG" to CountryRule("65", nationalLengths = 8..8),
            "HK" to CountryRule("852", nationalLengths = 8..8),
            "MX" to CountryRule("52", nationalLengths = 10..10),
            "QA" to CountryRule("974", nationalLengths = 8..8),
            "KW" to CountryRule("965", nationalLengths = 8..8)
    )

    private fun isInvisibleOrFormat(ch: Char): Boolean =
            ch.category == CharCategory.FORMAT ||
                    ch == '\u200B' ||
                    ch == '\u200C' ||
                    ch == '\u200D' ||
                    ch == '\u200E' ||
                    ch == '\u200F' ||
                    ch in '\u202A'..'\u202E' ||
                    ch == '\u2060' ||
                    ch in '\u2066'..'\u2069' ||
                    ch == '\uFEFF' ||
                    ch == '\u061C' ||
                    ch == '\u00AD'

    private fun isSeparator(ch: Char): Boolean =
            ch.isWhitespace() ||
                    Character.isSpaceChar(ch) ||
                    ch == '\u00A0' ||
                    ch == '\u202F' ||
                    ch == '-' ||
                    ch in '\u2010'..'\u2015' ||
                    ch == '\u2212' ||
                    ch == '\uFF0D' ||
                    ch == '(' ||
                    ch == ')' ||
                    ch == '\uFF08' ||
                    ch == '\uFF09' ||
                    ch == '.'

    private fun keypadDigit(ch: Char): Char? =
            when (ch.uppercaseChar()) {
                'A', 'B', 'C' -> '2'
                'D', 'E', 'F' -> '3'
                'G', 'H', 'I' -> '4'
                'J', 'K', 'L' -> '5'
                'M', 'N', 'O' -> '6'
                'P', 'Q', 'R', 'S' -> '7'
                'T', 'U', 'V' -> '8'
                'W', 'X', 'Y', 'Z' -> '9'
                else -> null
            }

    /**
     * Sanitises a phone number for SMS sending:
     * - Drops DTMF wait/pause suffixes starting at ';' or ','.
     * - Strips invisible BiDi/zero-width/format chars, whitespace/NBSP, dashes, parens, and dots.
     * - Normalises Unicode decimal digits (e.g. Arabic-Indic, Persian, full-width) to ASCII.
     * - Converts ITU-T E.161 keypad letters in vanity numbers (e.g. "1300-FLOWERS") once at least
     *   one digit has appeared, while still rejecting letter-leading strings like "Call 555".
     * - Preserves an optional single leading '+' (or full-width '＋'), and rejects mid-string '+'
     *   or unexpected symbols.
     * - Requires at least 3 digits (including at least one numeric digit).
     *
     * @return cleaned number (e.g. "+61412345678" or "0412345678"), or null if invalid.
     */
    fun sanitize(raw: String): String? {
        val networkPortion = raw.substringBefore(';').substringBefore(',')
        val out = StringBuilder(networkPortion.length)
        var digits = 0
        var numericDigits = 0
        for (ch in networkPortion) {
            if (isInvisibleOrFormat(ch) || isSeparator(ch)) continue
            when {
                (ch == '+' || ch == '\uFF0B') && out.isEmpty() -> out.append('+')
                Character.isDigit(ch) -> {
                    val d = Character.digit(ch, 10)
                    if (d !in 0..9) return null
                    out.append(('0'.code + d).toChar())
                    digits++
                    numericDigits++
                }
                numericDigits > 0 -> {
                    val mapped = keypadDigit(ch) ?: return null
                    out.append(mapped)
                    digits++
                }
                else -> return null
            }
        }
        return if (digits >= MIN_DIGITS && numericDigits > 0) out.toString() else null
    }

    fun isValid(raw: String): Boolean = sanitize(raw) != null

    /**
     * Parses one or more phone numbers typed into a free-text input field.
     * Accepts ',', ';', or newline separators, rejects explicit DTMF pause/wait sequences
     * (",," or ";;"), and rejects split entries shorter than [MIN_SPLIT_DIGITS] digits so
     * pasted pause extensions like "02 9999 9999,123" never turn into short-code recipients.
     * A single unsplit short code (e.g. "5554") remains valid.
     *
     * @return list of sanitised numbers (empty if [raw] is blank), or null if any entry is invalid.
     */
    fun parseTypedNumbers(raw: String): List<String>? {
        if (raw.isBlank()) return emptyList()
        if (raw.contains(",,") || raw.contains(";;")) return null
        val entries = raw.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) return emptyList()
        val result = ArrayList<String>(entries.size)
        for (entry in entries) {
            val clean = sanitize(entry) ?: return null
            if (entries.size > 1 && clean.count { it in '0'..'9' } < MIN_SPLIT_DIGITS) {
                return null
            }
            result += clean
        }
        return result
    }

    /**
     * Sanitises a phone number for storage in [SmsSchedule.phoneNumber], guaranteeing that
     * [SmsSchedule.RECIPIENT_SEPARATOR] (';') and ',' DTMF suffixes or invisible format chars
     * never enter the stored string.
     */
    fun sanitizeForStorage(raw: String): String {
        sanitize(raw)?.let { return it }
        val networkPortion = raw.substringBefore(';').substringBefore(',')
        val out = StringBuilder(networkPortion.length)
        for (ch in networkPortion) {
            if (isInvisibleOrFormat(ch) || ch.isWhitespace() || Character.isSpaceChar(ch) ||
                    ch == '\u00A0' || ch == '\u202F'
            ) continue
            out.append(ch)
        }
        return out.toString()
    }

    /**
     * Computes a canonical key for deduplicating phone numbers across local and international
     * formats (e.g. "0412 345 678" vs "+61 412 345 678" when [countryIso] is "AU"), without
     * pulling in libphonenumber.
     */
    fun dedupeKey(raw: String, countryIso: String? = null): String {
        val cleaned =
                sanitize(raw)
                        ?: buildString {
                            val network = raw.substringBefore(';').substringBefore(',')
                            for (c in network) {
                                if ((c == '+' || c == '\uFF0B') && isEmpty()) {
                                    append('+')
                                } else if (Character.isDigit(c)) {
                                    val d = Character.digit(c, 10)
                                    if (d in 0..9) append(('0'.code + d).toChar())
                                }
                            }
                        }
        if (cleaned.isEmpty()) return ""

        val rule = COUNTRY_RULES[countryIso?.trim()?.uppercase(Locale.US)]

        if (cleaned.startsWith("+")) {
            if (rule != null &&
                    rule.trunkPrefix == "0" &&
                    cleaned.startsWith("+${rule.callingCode}0") &&
                    cleaned.length >= rule.callingCode.length + 8
            ) {
                return "+${rule.callingCode}${cleaned.substring(rule.callingCode.length + 2)}"
            }
            return cleaned
        }

        if (rule != null &&
                rule.iddPrefix.isNotEmpty() &&
                cleaned.startsWith(rule.iddPrefix) &&
                cleaned.length >= rule.iddPrefix.length + 7
        ) {
            return "+${cleaned.substring(rule.iddPrefix.length)}"
        }
        if (cleaned.startsWith("00") && cleaned.length >= 9) {
            return "+${cleaned.substring(2)}"
        }

        if (rule == null || cleaned.length <= 6) {
            return cleaned
        }

        if (rule.trunkPrefix.isNotEmpty() && cleaned.startsWith(rule.trunkPrefix)) {
            val rest = cleaned.substring(rule.trunkPrefix.length)
            return "+${rule.callingCode}$rest"
        }

        if (cleaned.startsWith(rule.callingCode) &&
                cleaned.length > rule.nationalLengths.last &&
                (cleaned.length - rule.callingCode.length) in rule.nationalLengths
        ) {
            return "+$cleaned"
        }

        return "+${rule.callingCode}$cleaned"
    }

    fun areSameNumber(a: String, b: String, countryIso: String? = null): Boolean {
        val keyA = dedupeKey(a, countryIso)
        val keyB = dedupeKey(b, countryIso)
        return keyA.isNotEmpty() && keyA == keyB
    }

    /**
     * Reads the device's 2-letter ISO country code from SIM, falling back to network, then locale.
     * Requires no runtime permissions.
     */
    fun deviceCountryIso(context: Context): String? {
        val tm =
                try {
                    context.getSystemService(TelephonyManager::class.java)
                } catch (_: Exception) {
                    null
                }
        val candidates = listOf(tm?.simCountryIso, tm?.networkCountryIso, Locale.getDefault().country)
        return candidates
                .firstOrNull { !it.isNullOrBlank() && it.trim().length == 2 }
                ?.trim()
                ?.uppercase(Locale.US)
    }
}
