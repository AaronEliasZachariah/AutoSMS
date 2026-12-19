# Code review: S1 send/scheduling path (commit 3f38a59)

Scope: receiver/AlarmReceiver.kt, worker/SmsSendRunner.kt, worker/SmsWorker.kt, worker/BatchSmsSender.kt,
worker/SmsDeliveryPolicy.kt, repository/SmsScheduleRepository.kt, utils/SmsScheduleManager.kt,
receiver/BootReceiver.kt. Read-only review. Paths are relative to app/src/main/java/com/elias/autosms/.

Summary: 1 BLOCKER, 6 SHOULD-FIX, 3 NIT. The main risk is the new direct-send path in AlarmReceiver.
WorkManager, `rescheduleAllEnabled()` and process-death recovery can't see it, so one schedule can
send twice or stop re-arming.

---

## 1. BLOCKER: Direct send can be sent again by `rescheduleAllEnabled()` (app open, rotation, boot, update, TIME_SET)
**Where:** receiver/AlarmReceiver.kt:42,81-95; repository/SmsScheduleRepository.kt:109-119,172 (`enqueueCatchUpWorker`); worker/SmsSendRunner.kt:137,255
**Scenario:** A 1–3 recipient schedule fires and the receiver sends it directly. This takes up to about 1 s of
handoff plus 7 s waiting for callbacks. During that time no WorkManager job exists, and `alarm_<id>` still holds
the slot that just fired, which is now in the past. If `MainActivity.onCreate` runs at this moment (the user
opens the app, rotates the screen, or taps the progress notification), or BootReceiver gets MY_PACKAGE_REPLACED
or TIME_SET, `rescheduleAllEnabled()` sees `alarmWasMissed && !hasPendingWork`. With the default settings
(sendIfMissed=true, cutoff 120 min) it calls `enqueueCatchUpWorker`. That uses
`enqueueImmediate` with a **new random sendRunId**, so `loadProgress` returns an empty set and every recipient
gets the SMS a second time. The process-death version is worse: if the receiver process is killed after handoff
(OEM killer, update, wake lock expiry), `alarm_<id>` stays in the past forever. The next app launch then sends
the whole batch again. Also, `clearProgress()` at the end of the direct run (line 255) deletes the only
record that would have prevented the duplicate.
**Fix:**
- (a) Make the run ID deterministic per occurrence: `sendRunId = "$scheduleId@$scheduledTime"` in AlarmReceiver,
  and pass `sendRunId = "${schedule.id}@$missedTime"` from `enqueueCatchUpWorker`. Note that `missedTime` is the
  stored alarm time, which equals the intent's `scheduled_time`.
- (b) Persist a "fired" marker before any handoff: in AlarmReceiver, before `execute`, write
  `alarmPrefs.edit(commit=true){ putLong("fired_$id", scheduledTime) }`. In `rescheduleAllEnabled` /
  `handleMissedAlarm`, do not catch up if `fired_<id> == storedAlarmTime`. In `SmsSendRunner`, keep progress
  for the occurrence instead of clearing it, or clear it only once the next occurrence is armed.

## 2. SHOULD-FIX: Cancellation runs the post-run `finally` as PERMANENT_FAILURE, which disables one-offs
**Where:** worker/SmsSendRunner.kt:51,297-300,339-361
**Scenario:** `outcome` starts as `PERMANENT_FAILURE` and the `CancellationException` branch rethrows without
changing it. The `NonCancellable` finally then sees an enabled one-off and calls
`shouldDisableOneOffAfterRun(false, PERMANENT_FAILURE) == true`, so it disables the schedule. Three ways this happens:
- The system stops a running SmsWorker (expedited job time limit, quota, OEM). WorkManager re-runs it with the
  same sendRunId, but the schedule is now disabled, so the remaining recipients are skipped silently.
- The user edits a one-off while it is sending. `update()` writes the new schedule, `cancelWork()` cancels the
  worker, and the worker's finally re-reads the **edited** row and disables it. The edited schedule never sends.
- The next AlarmReceiver calls `cancelUniqueWork`, which cancels a running retry.

**Fix:** Add `var cancelled = false`. In `catch (e: CancellationException)`, set `cancelled = true` before
rethrowing. Begin the finally with `if (cancelled) return@withContext` (or set
`outcome = SendRunOutcome.RETRY_SCHEDULED` there). Re-arming recurring schedules is still safe to do in that case.

## 3. SHOULD-FIX: If the direct path dies, the next recurring alarm is never armed
**Where:** receiver/AlarmReceiver.kt:81-95; worker/SmsSendRunner.kt:346-352
**Scenario:** On the direct path, the only code that arms the next occurrence is the `finally` in `execute`.
Before this commit the send ran in WorkManager, which re-runs after process death. Now the receiver has a
10 s wake lock (SmsDeliveryPolicy.kt:39) for work that can take 1 s + 7 s + DB + group lookup. If an OEM
background killer (Xiaomi, Huawei, Oppo), swipe-to-kill or OOM ends the process before `finally`, nothing
re-arms the alarm. The schedule stays silent until the user next opens the app or reboots. `setAlarmClock`
also removes the status-bar alarm icon, so the user gets no hint.
**Fix:** In AlarmReceiver, if the schedule is recurring and enabled, call
`SmsScheduleManager(appContext).scheduleRepeatingWork(schedule, isRescheduleForNextInterval = true, previousScheduledTime = scheduledTime)`
**before** `SmsSendRunner.execute`. The call is idempotent with the later one because it uses the same
PendingIntent requestCode. Do the same at the start of `SmsWorker.doWork` when attempt is 0.

## 4. SHOULD-FIX: Hourly schedules drift with every late (inexact) alarm
**Where:** worker/SmsDeliveryPolicy.kt:138-143 (`computeEffectiveLastSentAt`); utils/SmsScheduleManager.kt:52-53,309-316
**Scenario:** Exact alarms are denied by default for new installs on Android 13/14+, so the app uses
`setAndAllowWhileIdle`. Take an hourly schedule at :00. The alarm fires at 09:07, so `last_sent` = 09:07. The
next trigger is anchored to `lastSent`, giving 10:07, which fires at 10:12, then 11:12, and so on. The
lateness adds up each time, so "every hour at :00" ends up at random minutes. Catch-up sends after a reboot
move the grid to the boot time in the same way.
**Fix:** In `computeEffectiveLastSentAt`, return `scheduledTimeMillis` whenever it is `> 0`, so the slot is the
anchor and the actual send time never is. Use the truncated actual time only when `scheduledTime == 0`.
Update `SmsDeliveryPolicyTest` to match.

## 5. SHOULD-FIX: Group sends handed to the worker are re-checked for lateness after JobScheduler delay, then skipped
**Where:** receiver/AlarmReceiver.kt:101-111 (`skipLatenessCheck = false`); worker/SmsWorker.kt:60 (expedited only on API 31+); worker/SmsSendRunner.kt:77-106
**Scenario:** Schedules with 4 or more recipients go to SmsWorker. Two cases:
- On API 26–30 that is a normal job with no wake lock once the receiver finishes. Rare or restricted standby
  buckets, Doze maintenance windows and OEM job throttling can delay it by minutes to hours.
- On API 31+ with expedited quota exhausted, `RUN_AS_NON_EXPEDITED_WORK_REQUEST` has the same effect.

When the worker finally starts, it calls `evaluateLateness` against the alarm's `scheduledTime` with the
strict 1 min tolerance (sendIfMissed=false) or the cutoff. The alarm fired on time, but the group SMS is
skipped as `SKIPPED_LATE` with no notification, and a one-off is then disabled.
**Fix:** Run `evaluateLateness` in AlarmReceiver at the moment the alarm fires. The decision is already made
there for the direct path, and it is cheap. Then hand off with `skipLatenessCheck = true`. Optionally, on
API < 31, override `getForegroundInfo()` and expedite on every API level. That needs a notification channel,
plus `FOREGROUND_SERVICE` and, on 34+, a `foregroundServiceType` such as `shortService`.

On API 31–33 as written, expedited work without `getForegroundInfo` is correct, because WorkManager only
calls it below API 31. The gate at SmsDeliveryPolicy.kt:55 keeps it from being used on older versions, so
there is no crash.

## 6. SHOULD-FIX: The 7 s direct-path callback timeout reports failed sends as "sent" and skips the transient retry
**Where:** worker/SmsDeliveryPolicy.kt:38-39; worker/BatchSmsSender.kt (timed-out → `sent`)
**Scenario:** The direct path handles the most common case (1–3 recipients). With weak signal, a SENT callback
of `RESULT_ERROR_NO_SERVICE` or a generic failure often arrives after 7 s. By then the recipient is already
counted as sent (the "assume handed off" branch), so the late error is dropped as stale and no transient
backoff happens. `last_sent` is recorded and the user gets "Sent" while the SMS was never sent. That defeats the
radio-error retry this commit adds. The worker uses 30 s for the same wait.
**Fix:** Raise `DIRECT_SEND_CALLBACK_TIMEOUT_MS` to about 20_000 and `DIRECT_SEND_WAKE_LOCK_TIMEOUT_MS` to about
30_000. That is still well within the goAsync budget for background broadcasts (alarm broadcasts are not
foreground). Or, on timeout, hand the unconfirmed recipients to SmsWorker. The progress record keeps the
run ID, so that does not risk a double send.

## 7. SHOULD-FIX: After a reboot, a pending retry stops the next recurring alarm from being re-armed
**Where:** repository/SmsScheduleRepository.kt:111-114
**Scenario:** A recurring schedule has a transient retry queued in WorkManager, up to 10 min out and deferrable,
and the next occurrence has been stored (`alarm_<id>` > now). The device reboots, which clears AlarmManager.
BootReceiver sees `hasPendingWork == true` and `storedAlarmTime > now`, so it does nothing. The next alarm is
only re-armed if that retry worker actually reaches its `finally`. If the retry is deferred past the slot, the
occurrence is missed. If the retry is cancelled, the schedule stops until the next app launch, and the same
branch makes that launch skip it again while work is pending.
**Fix:** Inside `if (hasPendingWork)`, always call `scheduleRepeatingWork(schedule, allowCatchUp = true)` for
recurring schedules, whatever `storedAlarmTime` is. Re-arming is idempotent.

## 8. NIT: Moving the clock back can re-send the same slot
**Where:** utils/SmsScheduleManager.kt:309-316,389
**Scenario:** An hourly schedule sends at 09:00, then the user (or a large NITZ correction) sets the clock back
to 07:05. On TIME_SET, `nextTriggerAt` sets `anchor = lastSent` (09:00). The loop only runs while the anchor
is `<= now`, so the result is 09:00 itself, the slot that was already sent. Daily schedules repeat today's
slot the same way.
**Fix:** For recurring schedules with `lastSentAtMillis > 0`, step until `anchor > max(now, lastSentAtMillis)`.

## 9. NIT: "Don't send if missed" plus an inexact alarm can still send hours late
**Where:** worker/SmsDeliveryPolicy.kt:73,86
**Scenario:** With sendIfMissed=false, exact access denied and cutoff "No limit", the phone is off for 2 days.
On boot, `shouldCatchUpMissedAlarm` returns true and the message is sent 2 days late, even though the user
turned "send if missed" off. The inexact exemption was meant to cover a few minutes of alarm slop, not an
outage.
**Fix:** When `!sendIfMissed && wasInexactAlarm`, allow only a bounded slack, for example a new constant
`INEXACT_ALARM_TOLERANCE_MINUTES = 15`, rather than the full cutoff. Apply this in both `evaluateLateness`
and `shouldCatchUpMissedAlarm`.

## 10. NIT: The 6 h "no limit" retry window is longer than hourly and short custom periods
**Where:** worker/SmsDeliveryPolicy.kt:48,94-127; receiver/AlarmReceiver.kt:82-83
**Scenario:** An hourly schedule fails with NO_SERVICE. Retries are planned for up to 6 h, but the next alarm's
`cancelUniqueWork` / `REPLACE` kills the chain after an hour. The previous slot's failed recipients never get
the message and the user gets no final notice for it.
**Fix:** Pass the next occurrence time into `planRetry` and cap `deadlineMillis` at `nextTrigger - 60_000`.
When the retry chain is cancelled or gives up, post the failure notice for the remaining recipients.
