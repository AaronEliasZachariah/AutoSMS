# Code review — commit ddc477b (S2: dual-SIM, pacing, UNCONFIRMED, PhoneNumbers, reminder cap, failure channel)

Scope: `git show ddc477b` only (plus direct callees: SmsWorker.enqueueImmediate, SmsDeliveryPolicy lateness/disable). Read-only review. Line numbers refer to files at ddc477b.

---

## 1. BLOCKER — Big-batch handoff to SmsWorker can skip or cut short the whole group without telling anyone
**File:** `worker/SmsSendRunner.kt:172-190` (handoff), interacting with `SmsDeliveryPolicy.kt:53,89` and `SmsWorker.kt:55-61`

**Scenario A (strict schedule):** A group schedule with `sendIfMissed=false` and an exact alarm has more than 25 parts. The receiver checks lateness and finds it on time, then calls `enqueueImmediate(..., skipLatenessCheck = false)`, which resets `KEY_RETRY_ATTEMPT` to 0. If the expedited quota has run out, `RUN_AS_NON_EXPEDITED_WORK_REQUEST` applies. Under Doze or App Standby that work can easily start more than 1 minute late (`EXACT_ALARM_STRICT_TOLERANCE_MINUTES = 1`). The worker then hits `SKIP_STRICT_LATE` and returns with no notification. Nobody gets the message, and a one-off schedule is disabled because the outcome is not RETRY_SCHEDULED.

**Scenario B (large group):** Pacing at 25 parts per 65 s means about 225 parts take roughly 10 minutes. For example, 120 members × 2-part message = 240 parts. That goes past WorkManager's 10-minute execution limit and the worker gets stopped. The `CancellationException` path is taken, `outcome` stays at its default `PERMANENT_FAILURE`, and `finally` disables the one-off or moves the recurring schedule on to its next time. If WorkManager re-runs the stopped work, it is still `attempt=0` with `skipLateness=false`, so the lateness check skips the remaining members. Again, nothing tells the user.

**Fix:**
- Pass `skipLatenessCheck = true` on this handoff, since lateness was already checked in the receiver.
- Don't run one long paced loop in a single worker. Send at most `DEFAULT_MAX_PARTS_PER_WINDOW` parts per worker run. Then `enqueueRetry(sendRunId, retryAttempt = attemptIndex + 1, delayMs = 65_000, skipLatenessCheck = true)` for the rest (`alreadySent` already makes this safe to resume). This also avoids the Android 14 FGS-type and Play declaration issues that `setForeground` would bring.
- In the `CancellationException` branch, set `outcome = RETRY_SCHEDULED` (or skip the `finally` disable) when the work was stopped rather than finished.

## 2. SHOULD-FIX — "Unconfirmed" recipients show up as "Sent" on the next retry attempt
**File:** `worker/SmsSendRunner.kt:262-265`, `worker/BatchSmsSender.kt:273`

**Scenario:** Attempt 0 has 10 recipients. A gets a timeout (unconfirmed) and B fails with NO_SERVICE. The timed-out recipient stays `markSent(true)` on disk, as intended, so it isn't double-sent. `planRetry` then schedules a retry for B. On attempt 1, A is in `alreadySent` but not in *this* attempt's `unconfirmed`, so `confirmedSent` includes A. The final notice says "Sent to A, …" and `AppPrefs.recordSuccessfulSend` counts it. The UNCONFIRMED status this commit added is lost whenever any retry happens.

**Fix:** Save unconfirmed numbers next to the progress set. For example, use a second key `u_$scheduleId` = `sendRunId|n1;n2`, written when a tracker times out. On later attempts, count `alreadySent ∩ storedUnconfirmed` as unconfirmed instead of sent. Clear it in `clearProgress`.

## 3. SHOULD-FIX — Rate limiter only counts the current batch, so two schedules at the same time still hit Android's 30/min limit
**File:** `worker/BatchSmsSender.kt:131` (`windowHistory` is local to `sendBatch`)

**Scenario:** Two group schedules both fire at 09:00, each with 20 single-part recipients. Each one paces itself to 25 per 65 s, but together they send 40 parts in under 20 s. A direct receiver send or a test SMS a few seconds earlier isn't counted either. Android's `SmsUsageMonitor` counts per package. Once over the limit it shows the "app is sending a large number of messages" dialog. In the background that usually means no SENT callback, so recipients end up UNCONFIRMED. If the user taps Deny, everything left fails with `LIMIT_EXCEEDED`.

**Fix:** Move the window into one process-wide `object SmsRateLimiter` with a `Mutex`. Save the timestamps and part counts to SharedPreferences so they survive the receiver→worker process hop. Every `sendTextMessage` and `sendMultipartTextMessage` call site should acquire from it: batch, direct receiver send, and test SMS.

## 4. SHOULD-FIX — The stricter `sanitize` silently drops numbers that already worked
**File:** `data/PhoneNumbers.kt:136` (`ch in '0'..'9'`, anything else returns null). Used at send time in `data/GroupResolver.kt:26` and `SmsSendRunner.kt:121-126`.

**Scenario:** Numbers that already sent fine before this commit now return null and are dropped with no log or notification:
- Group members or saved schedules with Arabic-Indic or Persian digits (`٠٤١٢…`, `۰۹۱۲…`). These are common on AR, FA and UR keyboards and in contacts in EG, SA, AE, IR and PK.
- Full-width digits.
- Vanity numbers like `1300-FLOWERS`.

If every member is dropped, the user sees "Not sent: Family has no members", which is wrong. A non-group schedule returns `Result.failure()` with no notification at all.

**Fix:**
- In `sanitize`, map any `Character.isDigit(ch)` to `'0' + Character.digit(ch, 10)`. Run `PhoneNumberUtils.convertKeypadLettersToDigits` first, or keep letters only for storage.
- At send time, count the entries that were dropped. Show the "couldn't send to N invalid numbers" failure notice instead of the "no members" or "no recipients" path.

## 5. SHOULD-FIX — Typing several numbers with `;` silently drops all but the first; a `,` pause creates a fake recipient
**File:** `ui/AddEditScheduleActivity.kt:906`

**Scenario:** The old version split on `;`, so users who learned that habit type `0412345678;0413222333`. Now the string isn't split on `;`, `sanitize` cuts everything after `;` as a DTMF suffix, and only the first number is added. The field is cleared and no error is shown. The reverse case: pasting `02 9999 9999,,123` splits on `,` and adds `123` as a separate recipient, because 3 digits counts as valid. That sends an SMS to a short code.

**Fix:** In the typed field (unlike contact data), split on `;` too: `raw.split(',', ';', '\n')`. Also reject entries with fewer than 6 digits that came from a split. Or simpler: refuse any entry that `sanitize` shortens (where `networkPortion != raw`) and show an error.

## 6. SHOULD-FIX — Retries that span the app update can double-send, because progress uses raw numbers and recipients are now sanitized
**File:** `worker/SmsSendRunner.kt:144-145` (`loadProgress`) vs `:121-126` and `GroupResolver.kt:26`

**Scenario:** On 1.9.2, a group run hands off `"0412 345 678"` and saves that raw string in the progress prefs. A retry is queued for a failed member. The user updates to this build. The retry recipients are now sanitized (`"0412345678"`), `it.number !in alreadySent` is true, and that member gets the SMS again.

**Fix:** Normalize on load: `parts[1].split(';').mapNotNull { PhoneNumbers.sanitize(it) ?: it }.toSet()`. Better still, compare on `dedupeKey(number, countryIso)` in both `markSent` and the `pending` filter.

## 7. SHOULD-FIX — Reminder Mode for more than 20 recipients gives no way to send, but still counts as delivered
**File:** `utils/SmsFallbackNotifier.kt:124-143`; outcome in `SmsSendRunner.kt:148-153`

**Scenario:** Reminder mode is on (no SEND_SMS) and the group has 21 members. The plan posts one summary notification. Its only actions are "open app" and "turn on texting", and nothing lets the user compose for any recipient. `notifyDue` still returns true, so the outcome is `FALLBACK_NOTIFIED`, the one-off is disabled, and the reminder is gone for good. Going from 20 to 21 members removes the ability to send for all 21.

**Fix:** Post the first 19 individually, plus a group summary saying "+N more — tap to open". That summary should open an in-app list with a per-recipient compose button, reusing `buildComposeIntent`. Or add a "Next" action that re-posts the next chunk. Report `FALLBACK_NOTIFIED` only for recipients the user can actually act on.

## 8. SHOULD-FIX — The "can't send on this device" check almost never triggers
**File:** `worker/SmsManagerProvider.kt:54,70`

**Scenario:** On API 31+, `getSystemService(SmsManager::class.java)` returns an instance even on Wi-Fi-only tablets. On API ≤30, `SmsManager.getDefault()` never returns null. So the `notifySendUnavailable` and `perm_guide_test_sms_unavailable` paths never run. Tablets and phones with no SIM go through `sendTextMessage` instead. That either throws `UnsupportedOperationException` (counted as a generic failure with 3 non-transient retries) or returns GENERIC_FAILURE, and the user gets the misleading "Couldn't send" message.

**Fix:** Before resolving, return null if
`!pm.hasSystemFeature(if (SDK>=33) FEATURE_TELEPHONY_MESSAGING else FEATURE_TELEPHONY)` or
`!(getSystemService(TelephonyManager::class.java)?.isSmsCapable ?: false)`
or `tm.simState != SIM_STATE_READY` (none of these need a permission).

## 9. SHOULD-FIX — Dual-SIM set to "Ask every time" silently sends from the default voice/data SIM
**File:** `worker/SmsManagerProvider.kt:47` → `SmsSubscriptionPolicy.resolveSubscriptionId`

**Scenario:** A dual-SIM user has a personal SIM and a work SIM, with SMS set to "Ask every time". `getDefaultSubscriptionId()` returns the default voice SIM, or the data SIM if voice is also "ask". That may be the work line or a data-only eSIM. Messages go out from the wrong number, or fail with GENERIC_FAILURE on a data-only eSIM, and the user can't see why. The user never chose this SIM.

**Fix:** Use the fallback only when it is unambiguous. If `defaultSmsSubId` is invalid, show a Setup-health item saying "Pick a default SIM for SMS (Settings › SIMs › SMS)" with `Settings.ACTION_..._SIM` / network settings. Use `defaultSubId` only after the user opts in. Also name the SIM in the GENERIC failure text when `defaultSmsSubId` was invalid.

## 10. SHOULD-FIX — `dedupeKey` misreads local numbers that start with the country code, so duplicates get through (IN, IT, …)
**File:** `data/PhoneNumbers.kt:212-215`

**Scenario:** With country IN, a contact saved as `9123456789` (a valid 10-digit mobile) gives key `+9123456789`, because it starts with "91" and length ≥ 10. The same person saved as `+91 91234 56789` gives `+919123456789`. The keys differ, so both entries stay and the person gets the SMS twice. The same happens with IT mobiles starting `39…` and AU local numbers starting `61…` that are 10 or more digits long.

**Fix:** Treat a leading calling code as international only when the length is greater than the national number length. In practice, require `cleaned.length >= rule.callingCode.length + 9`, or add `nationalLength` to `CountryRule` (IN=10, AU=9, IT=9..10) and check `cleaned.length == cc.length + nationalLength`. Add tests for `IN: 9123456789 == +919123456789` and `AU: 0412345678 == +61412345678 == 61412345678`.

## 11. NIT — After a rate-limit hit, strict (exact, no send-if-missed) schedules always give up, but the copy suggests they'll retry
**File:** `worker/SmsDeliveryPolicy.kt:142-147`

**Scenario:** With a strict schedule, `deadlineMillis = anchor + 1 min`, so `remainingMillis < MIN_RATE_LIMIT_COOLDOWN_MS (60 s)` and the result is always GiveUp. Every recipient after the limit hit fails and gets "Couldn't send … rate limit reached". The user can't tell this is permanent.

**Fix:** For `LIMIT_EXCEEDED`, ignore the strict 1-minute window, since the delay is caused by the app's own pacing and not by the alarm being late. Or extend the copy: "…These weren't sent. Turn on 'Send if missed' to let AutoSMS retry."

## 12. NIT — Unconfirmed copy says "delivery confirmation" and "radio"
**File:** `res/values/strings.xml:133,135`

**Scenario:** The SENT callback means the carrier accepted the message, not that it was delivered. "From the radio" is jargon. Users may think the message failed and send it again by hand.

**Fix:** "Android didn't confirm this text was sent. It may still have gone out — check your Messages app before resending." Use the same wording in `sent_with_unconfirmed_notification_text`: "Not confirmed: %1$s. Check your Messages app before resending."
