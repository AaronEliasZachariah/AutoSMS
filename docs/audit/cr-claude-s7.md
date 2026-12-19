# Re-review of commit 2c1b526 ("S7: harden send path") against cr-claude-s1.md

Read-only. Paths are relative to app/src/main/java/com/elias/autosms/. Line numbers refer to the tree at 2c1b526.

## Status of the original findings

| # | Original finding | Status | Notes |
|---|---|---|---|
| 1 | BLOCKER: `rescheduleAllEnabled()` sends the direct path a second time | **FIXED** | The run ID is now `id@slot` in both AlarmReceiver and catch-up. AlarmReceiver writes a `fired_<id>` marker with `commit()` and keeps an in-process in-flight counter. `decideRescheduleAction` skips catch-up when `fired == stored`. Progress is no longer cleared after a successful run, and a rerun with nothing left to send returns early. The double-send is closed. The fix trades it for a silent missed send on process death; see N1. |
| 2 | Cancellation treated as PERMANENT_FAILURE disables one-offs | **PARTIAL** | The worker path is fixed: `CANCELLED` is a new outcome and `finally` returns early for it. The direct path still disables a one-off the user edited mid-send, and leaks the newly armed alarm; see N2. |
| 3 | Next recurring alarm never armed if the direct path dies | **FIXED** | AlarmReceiver.kt:85 now arms the next alarm before sending. SmsWorker does the same when `retryAttempt == 0`. Both calls are idempotent (same requestCode). |
| 4 | Hourly schedules drift with every late inexact alarm | **FIXED** | `computeEffectiveLastSentAt` now always uses the slot when `scheduledTime > 0`. |
| 5 | Group sends lateness-checked after JobScheduler delay | **FIXED** | Lateness is now checked in AlarmReceiver when the alarm fires, and `skipLatenessCheck = latenessChecked` is passed on. The optional part (expedited work below API 31 via `getForegroundInfo`) was not done, which is acceptable. |
| 6 | 7 s callback timeout reports failures as sent | **FIXED** | Now 20 s callback and 30 s wake lock. AlarmManager delivers on the background broadcast queue, which has a 60 s ANR budget, so this fits. |
| 7 | After reboot, pending retry stops the next alarm being re-armed | **FIXED** | `hasPendingWork && isRecurring` now returns `REARM_ONLY`. |
| 8 | Moving the clock back re-sends the same slot | **FIXED** | `nextTriggerAt` now steps past `max(now, lastSent)`. |
| 9 | "Don't send if missed" plus inexact alarm can send hours late | **FIXED, but too tight** | The 15 min tolerance (my own suggestion in S1) turns into silent skips on Android 13/14+ defaults; see N3. |
| 10 | 6 h retry window is longer than hourly/short periods | **PARTIAL** | `planRetry` now caps the deadline at `next - 60 s`. No notice is posted when the retry chain is cancelled by the next alarm; see N5. |

Summary of new issues: 0 BLOCKER, 3 SHOULD-FIX, 3 NIT. No new double-send through the
`rescheduleAllEnabled` path. The new risks are **missed sends and stuck alarms**: a process killed
after the fired marker is written, an edited one-off on the direct path, and the inexact tolerance.

---

## N1. SHOULD-FIX: The fired marker plus pre-arm make the direct path non-durable. A process kill means a silent missed send, and a one-off is disabled without sending
**Where:** receiver/AlarmReceiver.kt:78 (`markAlarmFired`), :85 (pre-arm), :138-151 (direct `execute`); worker/SmsDeliveryPolicy.kt:112-113; repository/SmsScheduleRepository.kt:155-160
**Scenario:** A 1–3 recipient schedule fires. AlarmReceiver commits `fired_<id> = slot` and, for recurring schedules, moves `alarm_<id>` on to the next slot. Then the process dies before or during `BatchSmsSender` (OEM killer on Xiaomi/Oppo/Huawei, swipe-away, OOM, app update, low-memory kill while the screen is off). Nothing in WorkManager covers the direct path. On the next `rescheduleAllEnabled()`:
- **Recurring:** `alarm_<id>` is in the future, so the action is `REARM_ONLY`. Recipients not yet in the progress record never get this occurrence. There is no notification.
- **One-off:** `fired == stored`, so the action is `DISABLE_ONE_OFF`. The schedule is turned off as if it had been sent, and the list shows it as done.

Before this commit, the same kill produced a double send. Now it produces a silent miss, and for one-offs that is arguably worse.
**Fix:** Add a durable backstop before the direct send, keyed to the same run ID so it can't double-send:
```kotlin
// in AlarmReceiver, right before SmsSendRunner.execute on the direct path
SmsWorker.enqueueDelayedBackstop(           // new helper: OneTimeWorkRequest with setInitialDelay(90s)
    appContext, scheduleId, contactName, phoneNumber, scheduledTime,
    wasInexactAlarm = effectiveInexact, sendRunId = sendRunId,
    existingWorkPolicy = ExistingWorkPolicy.REPLACE, skipLatenessCheck = true
).result.get()
```
Replace the current `cancelUniqueWork` at :139 with this enqueue. When the direct run finishes cleanly (outcome ≠ RETRY_SCHEDULED), cancel it. A retry already REPLACEs it. If the process died, the backstop runs and `loadProgress(id@slot)` filters out recipients already handed off; a fully sent run hits the `pending.isEmpty()` early return. While the backstop is ENQUEUED, `hasPendingWork` is true, so `decideRescheduleAction` returns NO_OP/REARM_ONLY rather than DISABLE_ONE_OFF. Because the backstop needs `skipLatenessCheck = true`, the lateness decision already made in the receiver still holds.

## N2. SHOULD-FIX: An edited one-off is disabled by the in-flight direct send, and its new alarm leaks (alarm icon stays, never sends)
**Where:** worker/SmsSendRunner.kt:441-466 (finally → `updateEnabled(false)` + `clearStoredAlarm`); receiver/AlarmReceiver.kt:114-115 (same pattern on the lateness-skip path)
**Scenario:** A one-off fires and the direct path starts its 20 s callback wait. The user edits the schedule, changing the time to tomorrow. `update()` writes the row, `cancelWork()` (which can't cancel the receiver's coroutine) clears `fired_`, and `scheduleRepeatingWork` arms the new `setAlarmClock`. The receiver's `finally` then reads the **edited** row (enabled, one-off) with outcome SENT and disables it. `clearStoredAlarm` only removes prefs and never cancels the alarm. Result: the edited schedule shows as off, and the status-bar alarm icon stays until tomorrow. Then the alarm fires, sees the schedule disabled, and does nothing. This is the direct-path half of original #2. Widening the callback timeout from 7 s to 20 s widens the window.
**Fix:** In the finally (and in the AlarmReceiver skip path), disable only if the stored alarm still belongs to this occurrence, and cancel the PendingIntent when disabling:
```kotlin
val stored = smsScheduleManager.getStoredAlarmTime(scheduleId)
val rearmedByEdit = scheduledTime > 0L && stored > scheduledTime
if (!rearmedByEdit && shouldDisableOneOffAfterRun(false, outcome)) {
    database.smsScheduleDao().updateEnabled(scheduleId, false)
    smsScheduleManager.cancelAlarm(scheduleId)
    smsScheduleManager.clearStoredAlarm(scheduleId)
}
```

## N3. SHOULD-FIX: The 15 min inexact tolerance silently skips sends on default Android 13/14+ installs
**Where:** worker/SmsDeliveryPolicy.kt:62 (`INEXACT_ALARM_TOLERANCE_MINUTES = 15L`), used by `evaluateLateness`, `shouldCatchUpMissedAlarm` and `planRetry`; receiver/AlarmReceiver.kt:92-118
**Scenario:** On Android 13+ new installs, and Android 14+ generally, exact alarms are denied by default, so every alarm is `setAndAllowWhileIdle`. App standby buckets defer inexact alarms: up to about 30 min in the *frequent* bucket, about 2 h in *rare*, and once a day in *restricted*. A user with "Send if missed" off gets a schedule that fires 20–120 min late. That now returns `SKIP_STRICT_LATE`. The SMS is skipped with only a `Log.w`, and a one-off is disabled. Before this commit, the same alarm sent within the cutoff. The user reads "don't send if missed" as "don't send if my phone was off", not "skip because Android delayed the alarm".
**Fix:**
- Raise the tolerance to cover the rare-bucket deferral, for example `INEXACT_ALARM_TOLERANCE_MINUTES = 120L`, still bounded by the cutoff.
- On any `SKIPPED_LATE` from an inexact alarm, post a notification such as: "Message to {name} wasn't sent: Android delayed it by {n} min. Allow 'Alarms & reminders' for on-time sending." Its action should open `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` or the Setup checklist.
- Update `SmsDeliveryPolicyTest` to match.

## N4. NIT: The direct path's `cancelUniqueWork` isn't awaited, so it can race a running same-occurrence worker
**Where:** receiver/AlarmReceiver.kt:138-139
**Scenario:** A late inexact alarm fires while a catch-up `SmsWorker` for the same `id@slot` is already RUNNING. This happens when the user opened the app and the repository enqueued the catch-up, then the alarm arrives before `scheduleRepeatingWork`/`cancelAlarm` replaces it. The cancel is asynchronous and cooperative. The worker can finish dispatching its current recipient after the direct path has called `loadProgress`, so that recipient gets the SMS twice. The window is narrow, about one dispatch (350 ms plus `markSent`).
**Fix:** If N1 is applied, this goes away. Otherwise: if `getWorkInfosForUniqueWork` shows RUNNING work, skip the direct send and return, since the worker has the same run ID and will finish. If not, call `cancelUniqueWork(...).result.get()` before `execute`.

## N5. NIT: When the next alarm cancels a retry chain, the failure is silent (rest of original #10)
**Where:** receiver/AlarmReceiver.kt:139; worker/SmsSendRunner.kt:395-398 (CANCELLED → only `cancelSendProgress`)
**Scenario:** On an hourly schedule, slot 09:00 fails with NO_SERVICE. A retry is planned before 09:59, but it is a delayed, non-expedited job, and Doze or the standby bucket defers it past 10:00. The 10:00 alarm's `cancelUniqueWork` / `REPLACE` cancels it. The worker exits as CANCELLED, the progress notification is removed, and the user is never told that the 09:00 recipients didn't get it.
**Fix:** Before cancelling or replacing in AlarmReceiver, check the existing unique work. If its input `KEY_SEND_RUN_ID` ≠ the new `sendRunId`, post `SmsFallbackNotifier.notifySent(..., failed = <recipients not in progress>)`, or a simpler "Earlier message to {name} couldn't be sent", before replacing.

## N6. NIT: `awaitEnqueue` blocks without a timeout and treats a cancelled WorkManager future as coroutine cancellation
**Where:** worker/SmsSendRunner.kt:552-560; receiver/AlarmReceiver.kt:199-207
**Scenario:**
- `op.result.get()` has no timeout. If WorkManager initialises on a cold process, or its DB is slow on a busy device, this can stretch the receiver past the 30 s wake lock.
- In Kotlin/JVM, `kotlin.coroutines.cancellation.CancellationException` is the same type as `java.util.concurrent.CancellationException`. A cancelled `Operation` future is therefore rethrown as cancellation. In SmsSendRunner that sets `outcome = CANCELLED` and skips the finally. A one-off on the multipart-handoff path is then left enabled with no alarm and no pending work, and the next `rescheduleAllEnabled` disables it as fired.

**Fix:** Use `op.result.await()` from work-runtime-ktx inside `withTimeoutOrNull(5_000)`. Rethrow cancellation only when the coroutine itself is cancelled (`coroutineContext.ensureActive()`); log other cancellation and carry on.
