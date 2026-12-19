# AutoSMS 1.9.3 device results

19 December 2026, local device times. Build 14, feature branch `feat/1.9.3-sms-permission-guide`. This report covers the two requested phones. PASS means the stated behaviour was observed. PARTIAL identifies an untested part of a check. A successful Android sent result proves radio acceptance, not delivery to an inbox.

| Check | Galaxy S24 Ultra · SM-S928B · Android 17 / API 37 · One UI 9 | Galaxy A23 5G · SM-A236E · Android 14 / API 34 · One UI 6.1 |
|---|---|---|
| a. Fresh disclosure, deny and restore SMS | PASS. Continue opened the Android permission prompt. Deny opened the in-app guide. Allow and the Android grant returned to Setup health with SMS on. | PASS. Same flow, including a verified runtime grant. |
| b. Two minutes ahead, screen off, sent notification | PASS. A 22:20:16.767 exact trigger fired 323 ms late with the screen off. Android confirmed one part at 22:20:18.458. The sent notification was active. | NOT RUN. Both voice registrations reported out of service. No radio test was attempted. |
| c. Next daily date and reboot | PASS. Under December 2026 the card showed Sun 20 Dec at 6:12 am. A new numberless daily fixture for 06:18 returned after restart at epoch 1797707880000. The card matched it. | PASS. Sun 20 Dec, 6:12 am. The 06:12 alarm returned at epoch 1797707520000 after restart. |
| d. Three recipients | PASS for a simulated group. One progress notice changed to a single “Sent to 3” notice. | PASS for the same simulation. No telephony call. |
| e. Alarms & reminders off | PASS. Setup health showed Allow and the main banner warned of delay. The inexact alarm fired 4.815 s after its target. One part was confirmed. | PARTIAL. Setup health and the banner identified the problem. An inexact alarm was registered and restored. No carrier check. |
| f. Force-stop, then reopen | PASS. No test alarm while stopped. On launch the daily slot returned at 1797707520000. | PASS. Same before/after observations and epoch. |
| g. Time zone and 24-hour clock | PASS after `9da60e2`. Sydney → Brisbane → Sydney. The card stayed at 06:12 and returned to 6:12 am on restoring clock preferences. | PASS after `9da60e2`. Melbourne → Brisbane → Melbourne. Same displayed times. |
| h. Rotate Create Schedule in dark mode at 200% font | PASS. The typed message survived real landscape rotation at 3120 × 1440. Date, time, Cancel and Save remained reachable by scrolling. | PASS. Same checks in 2408 × 1080 landscape. No clipping of the tested controls after scrolling. |

## Setup and boundaries

- After S14, checked onboarding, denial, re-enabling, Setup health, draft recreation and the first S24 alarm runs. Repeated the device checks after the UI and send changes. The daily slots moved from 1797707520000 to 1797711120000 in Brisbane and back. The 12/24-hour preference, automatic time zone, rotation and font settings were restored.
- The S24 already had a differently signed **debug** 1.9.2 with a live schedule. Its data and signature were preserved. An uncommitted build configuration gave debug 1.9.3 the separate application ID suffix `.devicecheck`. On the A23 the earlier Play build was removed before installing debug. Replacement installs used `adb install -r`. An isolated test ID was used for the A23 walkthrough.
- Only the S24 radio was used. A local instrumentation fixture obtained the S24's own number from its active subscription, checked it and used it as the sole destination. It called the real repository with a two-minute trigger and notifications enabled. A separate three-person dummy fixture exercised the progress and completion notifications without sending SMS. Repeated copies of a single number would be deduplicated. No device identifiers, numbers or message history are needed in this report.
- Exact access was toggled through Android app-ops. The guide was checked with access off. No forced deep-idle cycle, carrier delivery receipt, store-installed restricted-settings block or three-recipient carrier send was tested. The real screen-off check observed `mWakefulness=Dozing`.
- The S24 and A23 both passed the two Room migration tests (11 → 12 and 12 → 13). The installed debug update retained the scheduled daily alarms. Temporary test packages and schedules were removed on both phones. The original S24 package still reported 1.9.2 with one enabled schedule.
- The A23 group walkthrough passed in 51.522 seconds with SEND_SMS denied. It created a list, chose a time across midnight, invoked Save twice, chose reminder mode in the first-save disclosure, asserted exactly one enabled database row and deleted the group. The isolated package was removed afterwards.

## Screenshots

Open each device's `index.html` with the two adjacent PNGs. The amber outlines use the measured button bounds from the Android view hierarchy. The first highlights Allow for SMS and the second highlights Allow beside Alarms & reminders.

| Phone | Annotated views | Original captures |
|---|---|---|
| Galaxy S24 Ultra | [Guide and Setup health](../screenshots/SM-S928B/index.html) | [Guide](../screenshots/SM-S928B/guide.png) · [Health](../screenshots/SM-S928B/health.png) |
| Galaxy A23 5G | [Guide and Setup health](../screenshots/SM-A236E/index.html) | [Guide](../screenshots/SM-A236E/guide.png) · [Health](../screenshots/SM-A236E/health.png) |

## Failures, changes and repeat observations

**Alarm persistence, fixed in `62b5baf`.** The first post-S14 run exited just after arming. The alarm was logged but the preferences file was missing when inspected immediately afterwards. Cancelled before its due time. Synchronous storage survived subsequent process exits. `5c546a2` also cancels an alarm on a failed write and rolls back a failed insertion.

```text
21:45:30.094 D/SmsScheduleManager: Alarm set for Device check at 2026-12-19 21:47:30 (Reschedule: false, inexact: true)
```

**Late sent callback, fixed in `3c54157`.** The initial inexact run timed out just before a success callback arrived. The radio outcome was unconfirmed in the app. The receiver now finishes the original broadcast after the backstop is durable and prioritises the sent callback. No automatic retry of an uncertain handoff.

```text
21:50:37.094 D/AlarmReceiver: Alarm fired for schedule 2 (Device check, inexact=true)
21:50:57.432 D/SmsSendRunner: Schedule 2: Recipient[0] callback timed out (0/1 parts received); marking unconfirmed
21:50:57.520 D/SmsSentReceiver: Ignored late/stale SMS sent callback (token=[redacted], part=0, result=-1)
21:54:13.627 D/SmsSendRunner: Schedule 4: Recipient[0] confirmed sent (1/1 parts)
22:12:01.537 D/AlarmReceiver: Alarm fired for schedule 1 (Device check, inexact=true)
22:12:03.207 D/SmsSendRunner: Schedule 1: Recipient[0] confirmed sent (1/1 parts)
22:20:17.090 D/AlarmReceiver: Alarm fired for schedule 4 (Device check, inexact=false)
22:20:18.461 D/SmsSendRunner: Schedule 4 finished: sent=1/1, failed=0, unsent=0, unconfirmed=0
```

**Time-zone card, fixed in `9da60e2`.** After the return to daylight saving time, the UI still showed 07:12 on both phones while the scheduler logged 06:12. The list now observes the persisted slot and clock preference. Repeat runs showed the correct 06:12 with matching alarm timestamps.

```text
22:13:04.673 D/SmsScheduleManager: Alarm set for Device check at 2026-12-20 06:12:00 (Reschedule: false, inexact: false)
22:13:11.558 D/SmsScheduleManager: Alarm set for Device check at 2026-12-20 06:12:00 (Reschedule: false, inexact: true)
```

**A23 walkthrough fixture, `967457b`.** The test set an hour across midnight without changing the period. The updated walkthrough taps the appropriate AM/PM button on 12-hour devices.

```text
22:27:35.268 E/TestRunner: org.junit.ComparisonFailure: selected time expected:<12:27 [a]m> but was:<12:27 [p]m>
```

## Additional evidence

```text
22:09:53.499 I/System.out: progress=[Sending to 3 people…]
22:09:54.360 I/System.out: final=[Sent to 3]
22:12:18.230 I/System.out: progress=[Sending to 3 people…]
22:12:19.101 I/System.out: final=[Sent to 3]
22:20:46.704 D/SmsScheduleManager: Alarm set for Device check at 2026-12-20 06:12:00 (Reschedule: false, inexact: true)
22:23:51.908 D/SmsScheduleManager: Alarm set for Device check at 2026-12-20 06:18:00 (Reschedule: false, inexact: false)
```
