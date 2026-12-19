# AutoSMS: Android permission and background-reliability audit (research only, no code)

App: AutoSMS (`com.elias.autosms`), distributed on Play, targetSdk 34+. Needs SEND_SMS, READ_CONTACTS (optional picker), POST_NOTIFICATIONS, exact alarms, and reliable background firing.
Researched 19 Dec 2026 (AEDT). Every claim has a source in §7. Where something comes only from community or forum reports, it is marked *(community)*. OEM component names are undocumented and change between ROM versions, so **always resolve them with `PackageManager.resolveActivity()` before launching, and fall back to `ACTION_APPLICATION_DETAILS_SETTINGS`.**

---

## 1. Top findings (read this first)

1. **App hibernation is the biggest silent killer for a scheduler.** If someone schedules a text months ahead and doesn't open the app, Android 12+ hibernates it. That **resets runtime permissions (SEND_SMS is lost)** and **blocks background alarms and jobs**. Scheduling alarms or running jobs does *not* count as app usage. Nothing is rescheduled when the app leaves hibernation. Fix: check `PackageManagerCompat.getUnusedAppRestrictionsStatus()` and send the user to `IntentCompat.createManageUnusedAppRestrictionsIntent()` ("Pause app activity if unused" → off) [S10].
2. **The exact-alarm permission starts denied on Android 14+.** `SCHEDULE_EXACT_ALARM` is denied by default for new installs of apps targeting 33+ (and after backup-restore). AutoSMS is an SMS scheduler, not an alarm-clock or calendar app, so **`USE_EXACT_ALARM` is not eligible**: declaring it risks Play rejection [S1][S2][S3]. Use `SCHEDULE_EXACT_ALARM`, check `canScheduleExactAlarms()`, send the user to `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`, and listen for `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. If the user revokes it, **the app is stopped and every exact alarm is cancelled** [S4].
3. **A battery-optimisation exemption request is defensible for AutoSMS.** Google's own table lists "Task automation app: core function is scheduling automated actions, such as for instant messaging" as **Acceptable** for `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` [S5]. Being on the power allowlist also exempts an app from the exact-alarm permission check [S1]. Play still prohibits the request unless the core function is affected, so ask only during the scheduling flow and with a clear explanation.
4. **SEND_SMS on Play depends on the Permissions Declaration.** Non-default-SMS apps get SEND_SMS only through an approved exception. **"Device automation"** (user-set triggers) is the closest fit [S6]. If the core use or the listing changes, resubmit the declaration, or the app risks removal.
5. **Restricted settings: Play installs are exempt; sideloads are not.** Android 13 restricted accessibility and notification-listener access for sideloaded apps. **Android 15 adds the SMS runtime permissions** (and the SMS and Dialer roles). For a sideloaded APK, the SMS toggle is greyed out until the user taps App info → ⋮ → *Allow restricted settings* [S7][S8][S9]. Play and other allowlisted store installs are not affected [S8]. This matters only if an APK is ever handed out from the website or for testing.
6. **OEM SMS gates beyond Android permissions:**
   - **Xiaomi MIUI/HyperOS** can show a confirmation for every SMS even when SEND_SMS is granted. Fix: set "Send SMS" to *Always allow* in Other permissions, or turn off MIUI optimisation (developer options) [S11][S12] *(community)*.
   - **ColorOS/OnePlus/realme** show "[App] will send SMS to [number]" with Send/Cancel and a countdown. Fix: Settings → Security/Privacy → Permissions → Send SMS = *Allow*. This isn't reliable on every model; the last resort is Developer options → *Disable permission monitoring* [S13][S14] *(community)*.
   - **All Android**: the AOSP `SmsUsageMonitor` per-app rate limit (main branch: **30 messages per 60 s**; older releases 30 per 30 min). Each part of a long message counts separately. Above the limit, a system dialog blocks sending until a person taps it [S15][S16]. Sends to premium short codes always prompt unless "Remember my choice" is ticked [S17].
7. **Samsung "Sleeping / Deep sleeping apps" and "Put unused apps to sleep"** stop alarms for apps not opened for about 3 days, and the setting can come back after firmware updates [S18]. Samsung has committed to standard behaviour since One UI 6 for apps targeting 14+, but that covers *foreground services*, not alarms or sleeping lists [S18][S19].
8. **Android 15: force-stop now cancels all PendingIntents (alarms).** The app gets `BOOT_COMPLETED` again only when the user launches it next. Re-arm every schedule on app start, on `BOOT_COMPLETED`, on `MY_PACKAGE_REPLACED`, on `TIME_SET`/`TIMEZONE_CHANGED`, and on the exact-alarm permission broadcast. Detect force-stops with `ApplicationStartInfo.wasForceStopped()` [S20].
9. **Android 16 adds JobScheduler runtime quotas** (which also apply to WorkManager), so **don't rely on WorkManager for the send itself.** Fire from the exact alarm's receiver: exact alarms are exempt from foreground-service start restrictions [S4][S21]. Use WorkManager only for retries and housekeeping.
10. **READ_CONTACTS faces a new Play policy.** For apps targeting Android 17 (API 37+), READ_CONTACTS is allowed only if the Contact Picker is insufficient. A declaration is due from 27 Jan 2027, and "choosing a contact" generally doesn't qualify [S22]. AutoSMS should use `ACTION_PICK` / `ACTION_PICK_CONTACTS` and drop READ_CONTACTS before moving targetSdk to 37.

---

## 2. Platform baseline (applies to every OEM)

| Area | Behaviour | Sources |
|---|---|---|
| SEND_SMS | Runtime "dangerous" permission. On Play it needs a Permissions Declaration (Device automation exception). | S6 |
| POST_NOTIFICATIONS (13+) | Runtime permission. Without it, "sent" and "failed" confirmations are invisible. Also, notification interaction counts as app usage for hibernation (dismissing doesn't). | S10 |
| Exact alarms | Android 14+: `SCHEDULE_EXACT_ALARM` denied by default for new installs targeting 33+. `USE_EXACT_ALARM` only for alarm, timer and calendar apps. Revoking it stops the app and cancels exact alarms. `setAlarmClock()` is never deferred and leaves Doze; `setExactAndAllowWhileIdle()` fires in Doze but at most about once per 9 min per app. | S1–S5 |
| Doze / App Standby | Standard `setExact()`, jobs and WorkManager are deferred in Doze. Use `setExactAndAllowWhileIdle()` or `setAlarmClock()` for the send. | S5 |
| Battery exemption | `isIgnoringBatteryOptimizations()` to check. `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (direct dialog, needs the `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission, acceptable for task automation) or `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (list, always allowed). | S5 |
| Hibernation (12+) | After a few months unused: permissions reset, no background alarms or jobs, nothing re-armed afterwards. Alarms and jobs don't count as usage. | S10 |
| Restricted settings | Android 13: a11y and notification listener. Android 15: plus SMS runtime permissions, SMS and Dialer roles, overlay, usage access, device admin, for apps from untrusted sources. Play exempt. | S7–S9 |
| Force-stop (15+) | All PendingIntents cancelled. `BOOT_COMPLETED` re-delivered on the next user launch. | S20 |
| Job quotas (16+) | Regular and expedited jobs get runtime quotas by standby bucket, including jobs started in the foreground or alongside an FGS. | S21 |
| SMS rate limit | `SmsUsageMonitor`: 30 messages per 60 s by default in current AOSP (30 per 30 min in older releases). OEMs and carriers can change it. The default SMS app is exempt. | S15, S16 |
| Android 15 OTP | OTP redaction affects *notification listeners* reading other apps' OTPs. It does **not** affect sending SMS. | S20 |

---

## 3. Per-OEM table: obstacle → user steps → deep link (with fallback)

Universal fallback, used whenever a launch fails: `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` with `package:com.elias.autosms`. A second fallback is `Settings.ACTION_SETTINGS`.

### 3.1 Pixel / stock Android (also baseline for Motorola and Nothing)
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| Exact alarms denied (14+) | Settings → Apps → Special app access → Alarms & reminders → AutoSMS → Allow | `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` + `package:` URI → app details |
| Battery "Optimised" or "Restricted" | App info → App battery usage → Allow background usage → **Unrestricted** | `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + `package:` → `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` → app details |
| Background restriction (9+) | App info → Battery → Background restriction → Remove | App details (detect with `ActivityManager.isBackgroundRestricted()`) |
| Hibernation | App info → turn off "Pause app activity if unused" | `IntentCompat.createManageUnusedAppRestrictionsIntent()` (startActivityForResult) |
| Notifications off | App info → Notifications → On | Runtime request; `ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE` |
| Sideload only (15+) | App info → ⋮ → Allow restricted settings → Permissions → SMS → Allow | App details |
Sources: S1, S4, S5, S7, S10, S23.

### 3.2 Samsung One UI 6–7
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| Sleeping / Deep sleeping apps; "Put unused apps to sleep" (≈3 days) | Settings → Battery (Device care → Battery) → Background usage limits → turn off *Put unused apps to sleep*; remove AutoSMS from Sleeping and Deep sleeping; add it to **Never sleeping apps** | Component `com.samsung.android.lool / com.samsung.android.sm.battery.ui.BatteryActivity`, then `com.samsung.android.sm.ui.battery.BatteryActivity`, then `com.samsung.android.sm.battery.ui.usage.CheckableAppListActivity` *(community, AutoStarter)* → app details |
| Per-app battery optimisation | App info → Battery → **Unrestricted** | Standard battery intents (§3.1) |
| Alarms & reminders list | Settings → Apps → Special access → Alarms & reminders | `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` |
| Adaptive battery / auto-optimise / Adaptive power saving | Battery → More battery settings → turn off Adaptive battery; Device care → Automation → turn off Auto-optimise | No public intent → `Intent.ACTION_POWER_USAGE_SUMMARY` → settings |
| Settings revert after firmware updates | Re-check after OS updates | Re-run the health check after `MY_PACKAGE_REPLACED` and on each app open |
| "Remove permissions if app is unused" | App info → turn off | Hibernation intent (§3.1) |
Sources: S18, S19, S24.

### 3.3 Xiaomi / Redmi / POCO (MIUI 12–14, HyperOS)
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| **Per-SMS confirmation even with SEND_SMS granted** | App info → App permissions → Other permissions / SMS → **Send SMS = Always allow**. If prompts continue: Developer options → turn off **MIUI optimisation** → reboot | `miui.intent.action.APP_PERM_EDITOR` on `com.miui.securitycenter / com.miui.permcenter.permissions.PermissionsEditorActivity` with `extra_pkgname` (MIUI 8+), then `…AppPermissionsEditorActivity` (MIUI 6–7) *(community)* → app details |
| Autostart off (default) | Security app → Permissions → Autostart → enable; MIUI 14+: App info → App permissions → **Background autostart** | `com.miui.securitycenter / com.miui.permcenter.autostart.AutoStartManagementActivity` → app details. Detect the state with the XomaDev/MIUI-autostart library |
| Battery saver restricts background | App info → Battery saver → **No restrictions** | Action `miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY` or component `com.miui.powerkeeper / com.miui.powerkeeper.ui.HiddenAppsConfigActivity` with extras `package_name`, `package_label` *(community)* → app details |
| Recents clean kills the app | Recents → long-press or drag down → Lock | Instructions only |
Sources: S11, S12, S25, S26, S27.

### 3.4 Oppo ColorOS / OnePlus OxygenOS 12+ / realme UI (shared ColorOS base)
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| **"AutoSMS will send SMS to [number]" prompt (Send/Cancel countdown)** | Settings → Privacy/Security → Permission manager → SMS / **Send SMS = Allow**. Last resort: Developer options → *Disable permission monitoring* | No public intent → app details (Permissions). Process seen: `com.oplus.safecenter` *(community)* |
| Auto-launch / startup manager | App info → **Allow auto-launch** (ColorOS 6+); realme: Battery → Power saving settings → App battery management → Allow auto-launch + background activity | `com.coloros.safecenter / com.coloros.safecenter.permission.startup.StartupAppListActivity`, then `com.coloros.safecenter / com.coloros.safecenter.startupapp.StartupAppListActivity`, then `com.oppo.safe / com.oppo.safe.permission.startup.StartupAppListActivity` *(community)*. OnePlus legacy: `com.oneplus.security / com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity` or action `com.android.settings.action.BACKGROUND_OPTIMIZE` → app details |
| Battery "Optimise" / background activity | App info → Battery usage → Allow background activity, Don't optimise | Standard battery intents (§3.1) |
| OnePlus reverts "Not optimised" at random; Deep/Advanced optimisation; Sleep standby optimisation | Battery → Battery optimisation → ⋮ → Advanced optimisation → off; lock the app in Recents | Instructions only |
| realme "App quick freeze", Super power saving | Remove AutoSMS from App quick freeze; avoid Super power saving | Instructions only |
| Premium short-code prompt | Tick "Remember my choice", or App info → Premium SMS access | Instructions only |
Sources: S13, S14, S17, S27, S28, S29, S30.

### 3.5 Vivo FuntouchOS / OriginOS (and iQOO)
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| Autostart required for background launch | Settings → More settings → Applications → **Autostart** → on (older: i Manager → App manager → Autostart manager) | `com.vivo.permissionmanager / com.vivo.permissionmanager.activity.BgStartUpManagerActivity`, then `com.iqoo.secure / com.iqoo.secure.ui.phoneoptimize.BgStartUpManager`, then `com.iqoo.secure / com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity` *(community)* → app details |
| **High background power consumption** | Settings → Battery → High background power consumption (or Background power consumption management) → enable AutoSMS | No public intent → `ACTION_POWER_USAGE_SUMMARY` → app details |
| Battery optimisation / unrestricted | App info → Battery → Unrestricted / Not optimised | Standard battery intents |
| Recents clean | Lock the app in Recents | Instructions only |
Sources: S27, S31.

### 3.6 Huawei EMUI / Honor MagicOS
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| **App launch "Manage automatically"** | Settings → search "App launch" (Honor: Settings → Apps/Battery → App launch) → turn off *Manage automatically* for AutoSMS → enable **Auto-launch, Secondary launch, Run in background** | Huawei: `com.huawei.systemmanager / com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity`, then `…optimize.process.ProtectActivity`. Honor (new package): `com.hihonor.systemmanager / .power.ui.HwPowerManagerActivity` *(community)*; older Honor uses the Huawei package → app details |
| Battery optimisation | Settings → Battery optimisation → All apps → AutoSMS → Don't allow | `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (Huawei: `com.android.settings/.Settings$HighPowerApplicationsActivity`) |
| PowerGenie / Smart tune-up (EMUI 9+) kills non-allowlisted apps | Turn off Smart tune-up; lock in Recents. Removing PowerGenie fully needs ADB (not user-friendly) | Instructions only |
| Honor official advice for third-party reminder apps | Same App launch steps plus lock in Recents (Honor recommends its built-in Clock or Calendar otherwise) | — |
Sources: S27, S32, S33, S34.

### 3.7 Motorola (My UX)
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| Hidden "Unrestricted" | App info → App battery usage → tap the row (not just the toggle) → **Unrestricted** | Standard battery intents |
| "Improve battery while inactive" (Battery care) | Settings → Battery → turn off. Reports say it still kills apps; the fix needs ADB | Instructions only |
| Adaptive battery, background restriction, "Managing background apps" (find it via search) | Turn off or allow | `ACTION_POWER_USAGE_SUMMARY` → app details |
Sources: S35.

### 3.8 Nothing OS
| Obstacle | User steps | Deep link → fallback |
|---|---|---|
| Optimised by default; "Restricted" set by accident | App info → App battery usage → Allow background usage → **Unrestricted** (Nothing support: turn off Optimise) | Standard battery intents |
| **Sleep standby optimisation** (non-AOSP, on by default) | Settings → Battery → turn off Sleep standby optimisation | No public intent → `ACTION_POWER_USAGE_SUMMARY` |
| Pause app activity if unused | App info → off | Hibernation intent |
Sources: S36, S37, S38. Community threads report delays even when set to Unrestricted *(community)*.

---

## 4. Prioritised in-app fixes

**P0: correctness (ship first)**
1. **Arm sends with `setAlarmClock()` or `setExactAndAllowWhileIdle()`, never WorkManager alone.** Do the send in the alarm receiver (`goAsync()`) or an exact-alarm-started FGS. Keep WorkManager for retries [S4][S5][S21].
2. **Re-arm on every entry point**: app launch, `BOOT_COMPLETED` (+ `LOCKED_BOOT_COMPLETED` if direct-boot-aware), `MY_PACKAGE_REPLACED`, `TIME_SET`/`TIMEZONE_CHANGED`, `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. Log `ApplicationStartInfo.wasForceStopped()` (35+) and tell the user that schedules were restored [S4][S20].
3. **Exact-alarm gate**: if `!canScheduleExactAlarms()`, show an explainer and then `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`. Re-check in `onResume`. Until it's granted, fall back to `setWindow()`/`setAndAllowWhileIdle()` and label schedules "approximate" [S1][S4]. **Do not declare `USE_EXACT_ALARM`** [S2][S3].
4. **Hibernation gate**: if `getUnusedAppRestrictionsStatus()` is API_30/API_30_BACKPORT/API_31 and the user has any schedule more than about 30 days out, prompt `createManageUnusedAppRestrictionsIntent()` [S10].
5. **Send-result handling**: always pass `sentIntent`. Map `RESULT_ERROR_LIMIT_EXCEEDED`, `GENERIC_FAILURE`, `NO_SERVICE` and `RADIO_OFF` to a clear "failed, tap to retry" notification. Treat "no callback within N min" as *probably blocked by an OEM confirmation* and surface the OEM fix [S12][S39].

**P1: reliability onboarding (a "Make sure texts send on time" checklist screen)**
6. Detect each item and show a green tick or a fix button: SEND_SMS · POST_NOTIFICATIONS · exact alarms · `isIgnoringBatteryOptimizations()` · `isBackgroundRestricted()` · hibernation status · (sideload) restricted settings.
7. **Battery exemption**: use `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (declare `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), justified as "task automation" [S5]. Ask only after the first schedule is created, never at cold start. State in the Play listing that scheduled sending is the core feature.
8. **OEM card**, keyed on `Build.MANUFACTURER`/`BRAND` (xiaomi/redmi/poco, samsung, oppo/oneplus/realme, vivo/iqoo, huawei/honor, motorola, nothing). Show 1–3 short steps from §3 with "Open settings". Try the OEM components in order using `resolveActivity()`, then app details. Track whether the user tapped "Done" (there's no API to verify Samsung sleeping lists, ColorOS auto-launch or Vivo high-power). Use XomaDev/MIUI-autostart for MIUI autostart state [S25].
9. **"Send a test text now" button** (to the user's own number) that reports success through `sentIntent`. It's the only way to catch the MIUI and ColorOS per-SMS prompts before a real scheduled send.

**P2: hardening**
10. **Rate-limit awareness**: count SMS *parts* (`SmsManager.divideMessage`). Queue bulk or group schedules at 25 parts or fewer per rolling minute (stay under 30 per 30 min if the device is on an older Android). Warn when the user schedules many recipients for the same minute [S15][S16].
11. Warn before scheduling to **short codes** (premium prompt) [S17].
12. **Re-check after OS updates** (Samsung and OnePlus revert settings) and after 3+ days of no app opens. A gentle "tap to confirm your schedules are healthy" notification also counts as usage against hibernation (interaction counts; dismissal doesn't) [S10][S18].
13. **Contacts**: switch to `ACTION_PICK` / `ACTION_PICK_CONTACTS` and remove READ_CONTACTS before targeting API 37 [S22].
14. **Sideload builds only**: detect `getInstallSourceInfo().installingPackageName != com.android.vending` and, on 15+, show the "Allow restricted settings" steps [S7][S8].

---

## 5. Play policy risks

| Risk | Status for AutoSMS | Action |
|---|---|---|
| SEND_SMS (SMS & Call Log policy) | Allowed only under an approved exception; **Device automation** fits | Keep the declaration current; the listing must prominently describe scheduled sending; never request READ/RECEIVE_SMS [S6] |
| USE_EXACT_ALARM | **Not eligible** (alarm, timer, calendar only); declaring it is subject to review and removal | Use SCHEDULE_EXACT_ALARM only [S2][S3] |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | "Task automation… scheduling automated actions" listed as Acceptable; Play still prohibits it unless the core function is affected | Use it with justification; keep `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` as the conservative alternative [S5] |
| READ_CONTACTS | Contact Picker required unless justified, for target 37+; enforcement from 27 Jan 2027 | Migrate to the picker [S22] |
| Foreground services | If an FGS is used for sending, declare the right type and Play FGS declaration | Prefer alarm receiver + short work (inference: no FGS type cleanly fits "send SMS") |

---

## 6. Gaps and caveats
- OEM component names come from open-source helpers (AutoStarter), CSDN and Stack Overflow, not OEM documentation. Expect breakage on new HyperOS, ColorOS 15+ and OriginOS 5+ builds. Verify on devices or Firebase Test Lab.
- There's no OEM documentation for the MIUI and ColorOS SMS confirmation behaviour; it's all community reports. Whether "Always allow" alone suffices varies by model.
- AOSP's `SmsUsageMonitor` default period changed (30 min → 1 min) in newer releases; the exact Android version of the change wasn't pinned. OEMs may override it either way.
- Samsung's One UI 6 commitment covers foreground services for apps targeting 14+. Whether sleeping-app lists still block alarms on One UI 7 isn't confirmed by an official source.
- Vivo and Nothing have no official developer documentation on these restrictions.

---

## 7. Sources
- S1 Android 14 exact alarms denied by default: https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
- S2 Play Exact Alarm permission policy (alarm/timer/calendar only): https://support.google.com/googleplay/android-developer/answer/9888170
- S3 Android 13 USE_EXACT_ALARM criteria: https://developer.android.com/about/versions/13/features
- S4 Schedule alarms (revocation stops app, FGS exemption, setAlarmClock): https://developer.android.com/develop/background-work/services/alarms
- S5 Doze/App Standby + acceptable exemption use cases: https://developer.android.com/training/monitoring-device-state/doze-standby
- S6 Play SMS/Call Log permissions policy: https://support.google.com/googleplay/android-developer/answer/10208820
- S7 Google Help, restricted settings: https://support.google.com/android/answer/12623953
- S8 Android 15 restricted settings expansion, Play/stores spared: https://www.androidpolice.com/android-15-sideloading-restrictions-dont-apply-to-third-party-app-stores ; https://www.androidauthority.com/android-15-restricted-settings-sideloading-3481098 ; CDD: https://source.android.com/docs/compatibility/15/android-15-cdd#restricted-settings
- S9 SO, SEND_SMS greyed out on Android 15: https://stackoverflow.com/questions/79310952/send-sms-permission-not-allowed-in-app-android-15
- S10 App hibernation: https://developer.android.com/topic/performance/app-hibernation
- S11 xiaomi.eu, set Send SMS to Always allow: https://xiaomi.eu/community/threads/your-device-does-not-support-sms-messaging-from-bank-app.67793
- S12 SMS Gateway docs, MIUI per-SMS confirmation and result codes: https://docs.sms-gate.app/faq/errors
- S13 SO, Oppo "will send SMS to" prompt / Disable permission monitoring: https://stackoverflow.com/questions/56275581/send-sms-programmatically-on-oppo-phones
- S14 SO, ColorOS confirmation on realme: https://stackoverflow.com/questions/53030250 ; OnePlus community (ColorOS 12): https://community.oneplus.com/thread/1537032 ; XDA (com.oplus.safecenter): https://xdaforums.com/t/text-messages-issues.4403605
- S15 AOSP SmsUsageMonitor (main, 30 per 60 s): https://android.googlesource.com/platform/frameworks/opt/telephony/+/refs/heads/main/src/java/com/android/internal/telephony/SmsUsageMonitor.java ; older (30 per 30 min): https://android.googlesource.com/platform/frameworks/base/+/dba8a81/telephony/java/com/android/internal/telephony/SmsUsageMonitor.java
- S16 AOSP dialog string: https://android.googlesource.com/platform/frameworks/base/+/HEAD/core/res/res/values/strings.xml ; XDA SMS limit: https://www.xda-developers.com/change-sms-limit-android
- S17 Premium SMS per-package policy: https://android.googlesource.com/platform/frameworks/base/+/76a61426876409bc6936697d7560bd8c8a6193c5%5E!/ ; SO: https://stackoverflow.com/questions/52526926
- S18 dontkillmyapp Samsung: https://dontkillmyapp.com/samsung
- S19 Android Developers Blog, consistency of background work (Samsung commitment): https://android-developers.googleblog.com/2023/05/improving-consistency-of-background-work-on-android.html
- S20 Android 15 behaviour changes, all apps (stopped state, OTP): https://developer.android.com/about/versions/15/behavior-changes-all
- S21 Android 16 behaviour changes, all apps (job quotas): https://developer.android.com/about/versions/16/behavior-changes-all
- S22 Play restricted permissions / Contacts policy: https://support.google.com/googleplay/android-developer/answer/16935362 ; deadlines: https://support.google.com/googleplay/android-developer/answer/12253906
- S23 dontkillmyapp AOSP/Google: https://dontkillmyapp.com/google
- S24 AutoStarter component list (Samsung/Xiaomi/Oppo/Vivo/Huawei/Honor/OnePlus): https://github.com/judemanutd/AutoStarter/blob/master/autostarter/src/main/java/com/judemanutd/autostarter/AutoStartPermissionHelper.kt
- S25 dontkillmyapp Xiaomi (+ MIUI-autostart detector): https://dontkillmyapp.com/xiaomi ; https://github.com/XomaDev/MIUI-autostart
- S26 MIUI battery saver intent: https://stackoverflow.com/questions/55322529/opening-miui-battery-saver-for-specific-apps
- S27 MIUI permission editor intents: https://stackoverflow.com/questions/33818970/how-to-open-app-permission-settings-in-miui-devices-programmatically (component names for others: S24)
- S28 dontkillmyapp OnePlus: https://dontkillmyapp.com/oneplus
- S29 dontkillmyapp Oppo: https://dontkillmyapp.com/oppo
- S30 dontkillmyapp realme: https://dontkillmyapp.com/realme
- S31 dontkillmyapp Vivo: https://dontkillmyapp.com/vivo
- S32 dontkillmyapp Huawei: https://dontkillmyapp.com/huawei
- S33 Honor support, third-party reminders: https://www.honor.com/my/support/content/en-us00423197/ ; background apps closed: https://www.honor.com/global/support/content/en-us00428704
- S34 Honor systemmanager component (CSDN): https://blog.csdn.net/weixin_42068745/article/details/129816224
- S35 dontkillmyapp Motorola: https://dontkillmyapp.com/motorola
- S36 Nothing support, apps won't run: https://support.nothing.tech/hc/en-us/articles/22754437093009-My-apps-won-t-run-What-can-I-do
- S37 Nothing Community, Sleep standby optimisation: https://nothing.community/d/28079-no-notifications-arrive-after-the-phone-is-on-standby
- S38 Android Central, Nothing OS non-AOSP background feature on by default: https://www.androidcentral.com/apps-software/nothing-os-2-review
- S39 SO, silent failure when the OEM prompt is denied: https://stackoverflow.com/questions/35623755/how-do-i-know-sms-sending-is-blocked-by-permission-check
