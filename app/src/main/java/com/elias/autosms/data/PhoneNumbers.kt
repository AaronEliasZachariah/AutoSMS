package com.elias.autosms.data

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Pure Kotlin phone number sanitising and libphonenumber-free country-aware deduplication.
 */
object PhoneNumbers {
    private const val MIN_DIGITS = 3

    private data class CountryRule(
            val callingCode: String,
            val trunkPrefix: String = "",
            val iddPrefix: String = ""
    )

    private val COUNTRY_RULES: Map<String, CountryRule> = mapOf(
            // Trunk "0"
            "AU" to CountryRule("61", "0", "0011"),
            "NZ" to CountryRule("64", "0"),
            "GB" to CountryRule("44", "0"),
            "IE" to CountryRule("353", "0"),
            "DE" to CountryRule("49", "0"),
            "FR" to CountryRule("33", "0"),
            "NL" to CountryRule("31", "0"),
            "BE" to CountryRule("32", "0"),
            "CH" to CountryRule("41", "0"),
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
            "TR" to CountryRule("90", "0"),
            "IL" to CountryRule("972", "0"),
            "EG" to CountryRule("20", "0"),
            "ZA" to CountryRule("27", "0"),
            "NG" to CountryRule("234", "0"),
            "KE" to CountryRule("254", "0"),
            "GH" to CountryRule("233", "0"),
            "MA" to CountryRule("212", "0"),
            "SA" to CountryRule("966", "0"),
            "AE" to CountryRule("971", "0"),
            "PK" to CountryRule("92", "0"),
            "IN" to CountryRule("91", "0"),
            "BD" to CountryRule("880", "0"),
            "LK" to CountryRule("94", "0"),
            "ID" to CountryRule("62", "0"),
            "MY" to CountryRule("60", "0"),
            "TH" to CountryRule("66", "0"),
            "VN" to CountryRule("84", "0"),
            "PH" to CountryRule("63", "0"),
            "JP" to CountryRule("81", "0"),
            "KR" to CountryRule("82", "0"),
            "TW" to CountryRule("886", "0"),
            "CN" to CountryRule("86", "0"),
            "BR" to CountryRule("55", "0"),
            "AR" to CountryRule("54", "0"),
            "CO" to CountryRule("57", "0"),
            "PE" to CountryRule("51", "0"),
            "VE" to CountryRule("58", "0"),
            "CL" to CountryRule("56", "0"),
            // Trunk "1" (NANP)
            "US" to CountryRule("1", "1", "011"),
            "CA" to CountryRule("1", "1", "011"),
            "PR" to CountryRule("1", "1", "011"),
            // Trunk "8" / "06"
            "RU" to CountryRule("7", "8"),
            "KZ" to CountryRule("7", "8"),
            "HU" to CountryRule("36", "06"),
            // Closed / no trunk
            "ES" to CountryRule("34"),
            "IT" to CountryRule("39"),
            "PT" to CountryRule("351"),
            "GR" to CountryRule("30"),
            "PL" to CountryRule("48"),
            "CZ" to CountryRule("420"),
            "DK" to CountryRule("45"),
            "NO" to CountryRule("47"),
            "SG" to CountryRule("65"),
            "HK" to CountryRule("852"),
            "MX" to CountryRule("52"),
            "QA" to CountryRule("974"),
            "KW" to CountryRule("965")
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
                    ch == '(' ||
                    ch == ')' ||
                    ch == '.'

    /**
     * Sanitises a phone number for SMS sending:
     * - Drops DTMF wait/pause suffixes starting at ';' or ','.
     * - Strips invisible BiDi/zero-width/format chars, whitespace/NBSP, dashes, parens, and dots.
     * - Preserves an optional single leading '+', and rejects mid-string '+', letters, or symbols.
     * - Requires at least 3 ASCII digits.
     *
     * @return cleaned number (e.g. "+61412345678" or "0412345678"), or null if invalid.
     */
    fun sanitize(raw: String): String? {
        val networkPortion = raw.substringBefore(';').substringBefore(',')
        val out = StringBuilder(networkPortion.length)
        var digits = 0
        for (ch in networkPortion) {
            if (isInvisibleOrFormat(ch) || isSeparator(ch)) continue
            when {
                ch == '+' && out.isEmpty() -> out.append('+')
                ch in '0'..'9' -> {
                    out.append(ch)
                    digits++
                }
                else -> return null
            }
        }
        return if (digits >= MIN_DIGITS) out.toString() else null
    }

    fun isValid(raw: String): Boolean = sanitize(raw) != null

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
                        ?: raw.substringBefore(';')
                                .substringBefore(',')
                                .filterIndexed { i, c -> (i == 0 && c == '+') || c in '0'..'9' }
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
                cleaned.length >= rule.callingCode.length + 8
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
