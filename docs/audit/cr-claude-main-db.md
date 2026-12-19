# Code review: main list, data and app start (read-only)

Scope: MainActivity, SmsScheduleAdapter, MainViewModel, SmsSchedule/Dao/Database, AutoSMSApplication, AppPrefs, ReviewPrompter, PermissionDisclosureActivity, AndroidManifest, backup XML, activity_main.xml, item_sms_schedule.xml.
Worktree: detached HEAD at `3f38a59`, not checked out as `feat/1.9.3-sms-permission-guide`. Line numbers refer to that commit.

**What checked out fine:** DB migrations. I compared the shipped 1.7 (v8) entity from commit `9bf447e` with `MIGRATION_8_11`. Together with `11_12`, it produces exactly the v12 `createSql` in `schemas/.../12.json`, including the FK and index on `group_members`. `MigrationTest` covers upgrades from v7, v8, v9, v10 and v11. Destructive fallback is limited to v1–6 and to downgrades. I found no migration crash path when upgrading from 1.6, 1.7 or 1.8. The manifest is also fine for targetSdk 36: receivers are not exported, there is no USE_EXACT_ALARM, FOREGROUND_SERVICE is removed and back-invoked is enabled.

No BLOCKERs. 10 findings.

---

### 1. SHOULD-FIX: Backup and device-transfer restore `autosms_prefs`, which breaks first run on a new phone
`res/xml/backup_rules.xml:9`, `res/xml/data_extraction_rules.xml:9,16`, `utils/AppPrefs.kt:36-40`, `ui/MainActivity.kt:385`, `ui/MainActivity.kt:409-413`
- **Scenario:** The user moves to a new phone with Google backup or device transfer. The DB is excluded, so no schedules come across. `autosms_prefs.xml` is restored, with `sms_disclosure_seen=true`, `sms_permission_asked=true`, `first_schedule_created=true` and the review counters. If SEND_SMS is not granted on the new device:
  - `checkPermissions()` skips the disclosure, so it never appears.
  - `wasSmsPermissionDenied()` returns true (asked && !granted). With `shouldShowRationale=false` on a fresh install, the disclosure "Continue" button (`PermissionDisclosureActivity.kt:75-80`) and `PermissionHealth.isSmsPermanentlyDenied` treat it as permanently denied. The user is sent to App info instead of getting the one-tap system dialog.
  - The battery-exemption dialog appears on the first cold start with zero schedules, against the app's own "only after first schedule" rule (task-automation justification).
  - A review card can show if `review_pending` came across.
- **Fix:** Exclude the prefs file in all three places:
  ```xml
  <exclude domain="sharedpref" path="autosms_prefs.xml" />
  ```
  Add it to `<full-backup-content>`, `<cloud-backup>` and `<device-transfer>`. These flags describe the device, not the user, so they shouldn't migrate. If review state should survive, split it into its own prefs file.

### 2. SHOULD-FIX: Turning a schedule back on is blocked without SEND_SMS, but creating one isn't
`ui/MainActivity.kt:200-211` (compare the comment at `:290-291`)
- **Scenario:** The user is in reminder (tap-to-send) mode and creates a schedule. It saves enabled and works. They switch it off, then on again. The switch snaps back off and the guide sheet opens. If they tap "Not now", the schedule can never be turned on again without granting SEND_SMS. That contradicts the "schedules can always be created / reminder mode" design and the disclosure's "Not now → reminder mode" promise.
- **Fix:** Always call `viewModel.toggleSchedule(schedule.id, turningOn)`. When `turningOn && !SmsPermission.isGranted(this)`, also reset `bannerDismissedUntilLeave = false` and call `updateReminderModeBanner()`. Optionally show a Snackbar like "Will remind you to tap send — enable auto-send" with an action that opens `SmsPermissionGuideSheet`. Drop `pendingEnableScheduleId`. It also gets lost on process death, because it isn't saved to `savedInstanceState`.

### 3. SHOULD-FIX: Users who decline SEND_SMS are never asked for POST_NOTIFICATIONS, so reminders are silently not shown on Android 13+
`ui/MainActivity.kt:64-66`, `ui/MainActivity.kt:275-277`
- **Scenario:** First launch on Android 13+. Disclosure → Continue → Deny. Then `wasSmsPermissionDenied` is true, so the guide sheet opens (`:66`) and no notification request is made. The user taps "Not now" on the sheet, and the result listener only asks for notifications `if (granted)`. The user is now in reminder mode without notification permission. `SmsFallbackNotifier` can't post, so nothing is sent and nothing is shown. The critical banner only covers SMS_OFF and EXACT_ALARMS_OFF, so nothing explains it.
- **Fix:** In the fragment-result listener, call `requestNotificationPermissionIfNeeded()` unconditionally after `updateReminderModeBanner()`. The process guard already prevents a second prompt. Optionally add a `NOTIFICATIONS_OFF` critical-banner state for when `!smsGranted && !notificationsGranted`.

### 4. SHOULD-FIX: Toggle callback uses a stale `schedule`, so rapid on/off leaves the switch and DB out of sync
`ui/adapter/SmsScheduleAdapter.kt:92`, `ui/MainActivity.kt:201`
- **Scenario:** A schedule is enabled. The user taps the switch off and quickly back on, before Room re-emits and the row rebinds. Both taps compute `turningOn = !schedule.isEnabled` from the same captured object (`isEnabled=true`), so both send `false`. The switch shows ON while the schedule is disabled and has no alarm. The reverse case can enable a schedule the user just turned off.
- **Fix:** Pass the switch's real state:
  ```kotlin
  // adapter
  private val onToggleClick: (SmsSchedule, Boolean) -> Unit
  switchEnabled.setOnCheckedChangeListener { _, isChecked -> onToggleClick(schedule, isChecked) }
  // MainActivity
  onToggleClick = { schedule, turningOn -> ... }
  ```

### 5. SHOULD-FIX: A dismissed SEND_SMS dialog (back or tap outside) is recorded as "permanently denied"
`ui/PermissionDisclosureActivity.kt:30-37, 75-80`
- **Scenario:** On Android 11+, dismissing the system dialog without choosing returns `granted=false` and leaves `shouldShowRequestPermissionRationale=false`. The code calls `setSmsPermissionDenied`. The next Continue then evaluates `permanentlyDenied = true` and sends the user to App info, even though the system dialog would still appear. The same false positive affects `PermissionHealth.isSmsPermanentlyDenied` and the guide sheet. On OEM settings screens such as MIUI or ColorOS, finding the SMS toggle is hard.
- **Fix:** Don't predict permanent denial before requesting. Always `requestSms.launch(...)`. In the callback, decide from what happened:
  ```kotlin
  val rationaleBefore = /* captured just before launch */
  if (!granted && !shouldShowRequestPermissionRationale(SEND_SMS) && (rationaleBefore || AppPrefs.wasSmsPermissionDenied(this))) {
      // system auto-denied without UI -> now route to Settings
  }
  ```
  Only call `setSmsPermissionDenied` when `granted == false && shouldShowRequestPermissionRationale(...) == true` (a real first deny), or when this is the second denial.

### 6. SHOULD-FIX: The review card can open over the permission guide sheet or the disclosure
`ui/MainActivity.kt:129-137`, `utils/ReviewPrompter.kt:33-39`
- **Scenario:** The user taps a "Fix SMS permission" notification (`EXTRA_OPEN_PERMISSION_GUIDE`). `onCreate`/`onNewIntent` shows the guide sheet, then `onResume` shows the review Dialog on top of it. It also happens when returning from App info with the sheet still open. The user dismisses the review card to reach the sheet. That counts as "Not now" (`ReviewPrompter.kt:98-100`) and uses up the single retry. Asking for a review in the middle of fixing a broken permission is also poor timing.
- **Fix:** In `onResume`, skip review and battery prompts when a flow is active:
  ```kotlin
  val busy = supportFragmentManager.findFragmentByTag(SmsPermissionGuideSheet.TAG) != null ||
             PermissionHealth.inspect(this).criticalBanner != CriticalBannerState.NONE
  if (!busy && !maybeShowPostFirstScheduleBatteryPrompt()) ReviewPrompter.maybeShow(this)
  ```
  Use the sheet's real tag. Not asking for a review while SMS or exact alarms are broken is also safer for ratings.

### 7. SHOULD-FIX: Schedule times always show in 12-hour AM/PM, ignoring the device's 24-hour setting and locale
`data/SmsSchedule.kt:68-79` (shown at `ui/adapter/SmsScheduleAdapter.kt:78`)
- **Scenario:** On a device set to 24-hour time (the default in most of Europe), "18:30" shows as "6:30 PM". "AM/PM" is hard-coded in English. This is inconsistent with the TimePicker, which follows the system setting.
- **Fix:** Format in the adapter with the system formatter:
  ```kotlin
  val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, schedule.hour); set(Calendar.MINUTE, schedule.minute) }
  textTime.text = android.text.format.DateFormat.getTimeFormat(ctx).format(cal.time)
  ```
  Keep `getFormattedTime()` only if notifications need a context-free version, and give it the same treatment there.

### 8. NIT: Raw English DB constants and hard-coded labels on the card
`ui/adapter/SmsScheduleAdapter.kt:104-112`, `res/layout/item_sms_schedule.xml:135,143`
- **Scenario:** `textFrequency` shows the stored constant ("Daily", "Hourly", "Yearly") and `every_format` puts in `periodUnit` ("Days"/"Hours"). The result is "Every 1 Days" and English text in any translation. The Edit and Delete buttons use literal `android:text="Edit"`/`"Delete"`, which breaks localisation and triggers lint HardcodedText.
- **Fix:** Map the constants to string resources, e.g. `when (frequency) { FREQUENCY_DAILY -> R.string.freq_daily … }`. Use plurals for custom periods: `resources.getQuantityString(R.plurals.every_n_days, period, period)` and `every_n_hours`. Use `@string/edit` / `@string/delete_button` in the XML.

### 9. NIT: The switch on each card has no accessible label
`res/layout/item_sms_schedule.xml:76-79`, `ui/adapter/SmsScheduleAdapter.kt:82`
- **Scenario:** TalkBack reads "Switch, on" for every card, with no recipient or time. With several schedules, the user can't tell which one they are disabling.
- **Fix:** In `bind()`, set `switchEnabled.contentDescription = ctx.getString(R.string.schedule_switch_cd, summaryName, textTime.text)` with a new string like "Schedule for %1$s at %2$s". Do the same for the Edit and Delete buttons, e.g. "Edit schedule for %1$s".

### 10. NIT: `isReady` is never read, so the splash isn't held until data loads, and sort choice resets every launch
`ui/MainActivity.kt:47, 312`, `viewmodel/MainViewModel.kt:29-30`
- **Scenario:** `installSplashScreen()` is called, but `setKeepOnScreenCondition` never is, so `isReady = true` has no effect. On a slow first DB open after an upgrade migration, the user briefly sees the empty-list area with no schedules or empty view. That reads as "my schedules are gone". Separately, the chosen sort order is only stored in memory and returns to "Created ↓" on every cold start.
- **Fix:** Add `splashScreen.setKeepOnScreenCondition { !isReady }` right after `installSplashScreen()`, or delete `isReady`. Store sort field and direction in `AppPrefs` and read them as the initial values of `_sortField`/`_sortDirection`.
