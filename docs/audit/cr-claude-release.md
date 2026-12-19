# Release-build readiness review: AutoSMS 1.9.3 (versionCode 14)

Reviewed at commit 2c1b526 (worktree checkout is detached HEAD). Read-only: no edits, no build run (no Android SDK in this sandbox).
Files read: app/build.gradle.kts, build.gradle.kts, settings.gradle.kts, gradle.properties, gradle/libs.versions.toml, app/proguard-rules.pro, AndroidManifest.xml, res/xml/backup_rules.xml, res/xml/data_extraction_rules.xml, app/schemas/, plus the code these call directly: SmsScheduleDatabase, SmsSchedule, SmsWorker, SmsDeliveryPolicy, SmsSendRunner (progress prefs), AppPrefs, MainActivity/PermissionDisclosureActivity (permission flow), SettingsIntents, AutoSMSApplication.

## Summary
I found nothing that works in debug but breaks after R8 (see "Checked, OK" below). The real problems are in the **backup rules**: two SharedPreferences files and the WorkManager database are still backed up. One of them skips the Play-required SMS disclosure on a restored phone. The other two copy phone numbers to the cloud, which the app's own comments say must not happen.

## Findings

### 1. SHOULD-FIX (Play-policy risk): restored `autosms_prefs` skips the SEND_SMS prominent disclosure on a new phone
- **Where:** `app/src/main/res/xml/backup_rules.xml:7-10`, `data_extraction_rules.xml:18-21` and `:24-27`. Neither excludes `autosms_prefs.xml` (`utils/AppPrefs.kt:8`).
- **Scenario:** The user installs 1.9.x, sees the disclosure, denies SMS (or grants it), then moves to a new phone through Google backup or device-to-device transfer. The schedules DB is excluded, so it doesn't come across. `autosms_prefs.xml` does, carrying `sms_disclosure_seen=true`, `sms_permission_asked=true` and possibly `sms_permission_denied=true`. On first launch on the new phone, SEND_SMS is not granted:
  - `MainActivity.kt:385`: `!isDisclosureSeen` is false, so **the disclosure is never shown**.
  - If they tap the banner, `PermissionDisclosureActivity.kt:75-80` sees `wasSmsPermissionDenied == true`. On a fresh install `shouldShowRequestPermissionRationale` is false, so it is treated as "permanently denied". The user is sent to App info with a toast, and **the system dialog is never offered** even though it was never shown on this device.
  - Review-card counters (`successful_auto_sends`, `review_*`) and `first_schedule_created` also come across, so a user with no schedules can get the review prompt or skip the battery ask.
- **Fix:** Add `<exclude domain="sharedpref" path="autosms_prefs.xml"/>` to `backup_rules.xml` and to both the `<cloud-backup>` and `<device-transfer>` sections of `data_extraction_rules.xml`. (Alternative: move the permission-flow keys into a separate prefs file and exclude only that one.)

### 2. SHOULD-FIX (privacy / Data-safety copy): `sms_send_progress.xml` stores recipient phone numbers and is backed up
- **Where:** `worker/SmsSendRunner.kt:35` (`PROGRESS_PREFS = "sms_send_progress"`) and `:544-547`, which write `runId|+61400…⁣+61411…`. The backup XMLs exclude only the DB and `sms_alarm_times.xml`.
- **Scenario:** After any send, the numbers that were handed to the radio sit in this file, and Auto Backup uploads it to Google Drive. `backup_rules.xml:3-6` says numbers are excluded "so a compromised Google account can't leak it". That isn't true, and the Play Data-safety form ("data not shared / stays on device") is weaker because of it.
- **Fix:** Add `<exclude domain="sharedpref" path="sms_send_progress.xml"/>` to all three blocks. Optionally clear the key once a run reaches a terminal state.

### 3. SHOULD-FIX (privacy): WorkManager's database (`androidx.work.workdb`) holds contact names and numbers and is backed up
- **Where:** `worker/SmsWorker.kt:53-63` and `:85-95` put `contactName` and `phoneNumber` into `inputData`, which WorkManager stores in its own Room DB under the `database` domain. Libraries cannot add backup rules, so the app's rules are the only place to exclude it.
- **Scenario:** Same leak as #2, with names as well. Restoring it also brings back pending `SmsWorker` rows for schedule IDs that don't exist on the new phone. That's harmless today because the worker looks the schedule up by ID, but it isn't needed.
- **Fix:** Add `androidx.work.workdb`, `androidx.work.workdb-shm` and `androidx.work.workdb-wal` (domain `database`) to all three blocks. Also consider dropping `KEY_CONTACT_NAME`/`KEY_PHONE_NUMBER` from `inputData`: `doWork` reloads the schedule by ID anyway.

### 4. SHOULD-FIX (release pipeline): no `signingConfig` on `release`, and signing files aren't git-ignored
- **Where:** `app/build.gradle.kts:28-35` (release block has no `signingConfig`). `.gitignore` ignores only `keystore/`, not `secure/`, `*.jks`, `*.keystore` or `keystore.properties`.
- **Scenario:** `./gradlew bundleRelease` (CI or command line) produces an **unsigned** AAB, which Play Console rejects. Only Studio's "Generate Signed Bundle" works. If the upload key or its properties file is ever put in `secure/` or the repo root, nothing stops `git add -A` from committing it.
- **Fix:** Add `signingConfigs { create("release") { … } }` that reads from a properties file outside VCS (for example `rootProject.file("secure/keystore.properties")`, only if it exists) and set `signingConfig = signingConfigs.getByName("release")` in `release`. Add `secure/`, `*.jks`, `*.keystore` and `keystore.properties` to `.gitignore`.

### 5. NIT: device-to-device transfer silently drops every schedule
- **Where:** `data_extraction_rules.xml:23-28`.
- **Scenario:** A user moving to a new phone with a cable or Quick Share expects their app data to come across, and finds an empty list with no explanation. Excluding the DB from cloud backup is defensible. Excluding it from a local, user-initiated transfer costs users a lot for little privacy gain.
- **Fix:** Either remove the `<device-transfer>` DB excludes (keep #1-#3's prefs/workdb excludes), or keep them and say so in the store listing/FAQ ("Schedules are not transferred to a new phone").

### 6. NIT: the ProGuard keep rule is broader than needed, and its comment is inaccurate
- **Where:** `app/proguard-rules.pro:8` and `:11`.
- **Scenario:** Room's generated `_Impl`/DAO code refers to entity fields directly, and Room ships its own consumer rules (`RoomDatabase` subclasses are kept for `Class.forName(…_Impl)`). Parcelize generates its own `CREATOR`. So this rule isn't what keeps release working. What it actually does is stop R8 from shrinking or obfuscating everything in `data/` (DAOs, `GroupResolver`, `MergeTags`, `PhoneNumbers`). Line 11 repeats what line 8 already covers.
- **Fix:** Keep the rule if you want a cheap safety margin for this release, but fix the comment ("belt-and-braces, not required"). Next release, narrow it to `-keep class com.elias.autosms.data.SmsSchedule`, `Recipient` and entity classes `{ <fields>; }`, or remove it and confirm with a minified release smoke test.

### 7. NIT: `gradle/libs.versions.toml` is stale and unused
- **Where:** `gradle/libs.versions.toml` lists `agp = 8.11.0`, `kotlin = 2.0.21` and Compose libs. The real build uses AGP **8.13.2** and Kotlin **2.2.21** (`build.gradle.kts:3-4`), with hard-coded coordinates in `app/build.gradle.kts`.
- **Scenario:** Someone bumping versions edits the catalog, and nothing changes. Dependabot/Renovate may open PRs against the dead file.
- **Fix:** Delete the file, or move `app/build.gradle.kts` onto it. Don't keep both.

### 8. NIT: Kotlin 2.2 compiler-flag and kapt deprecation noise
- **Where:** `app/build.gradle.kts:76` (`-Xjvm-default=all`). The `kotlin-kapt` plugin is used for Room.
- **Scenario:** On Kotlin 2.2.x, `-Xjvm-default` is deprecated in favour of `jvmDefault` (warning only). kapt is in maintenance mode. Neither breaks this release, but both add warnings that can hide real ones.
- **Fix:** `compilerOptions { jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY) }`. Plan a move from kapt to KSP (`com.google.devtools.ksp`, Room 2.7 supports it) after release.

### 9. NIT: Room schema history starts at v11, so the shipped v7/v8 migration paths can't be checked with MigrationTestHelper
- **Where:** `app/schemas/com.elias.autosms.data.SmsScheduleDatabase/` contains only `11.json` and `12.json`. `SmsScheduleDatabase.kt:77-78` registers 7→8, 8→11, 9→11, 10→11 and 11→12.
- **Scenario:** Production users on 1.6 (v8) take the 8→11→12 path. The JVM `MigrationSql` test checks the SQL, but nothing checks the result against Room's expected v12 schema starting from v8 (for example, a column default that doesn't match the entity causes `IllegalStateException: Migration didn't properly handle` at first launch).
- **Fix:** Recreate `7.json`/`8.json` by checking out the 1.4 and 1.7 tags and building with `exportSchema`, then add a `MigrationTestHelper` test for 8→12 and 7→12. If that's not practical before release, at least do a manual upgrade test on a device: install 1.6 from Play, then this AAB through internal testing.

### 10. NIT: BootReceiver doesn't handle OEM "quick boot" broadcasts
- **Where:** `AndroidManifest.xml:117-137`.
- **Scenario:** Some HTC/older Xiaomi/Huawei "fast boot" restarts send `android.intent.action.QUICKBOOT_POWERON` / `com.htc.intent.action.QUICKBOOT_POWERON` instead of `BOOT_COMPLETED`. Alarms aren't re-armed until the app is opened, or until TIME_SET/package-replaced happens to fire.
- **Fix:** Add one `<intent-filter>` per action for both. They are system-sent, so `exported="false"` still receives them. Make sure `BootReceiver` doesn't filter on `intent.action == BOOT_COMPLETED` only.

### 11. NIT (Play Console checklist, not code): declarations needed for this manifest
- **Where:** `AndroidManifest.xml:9`, `:20`, `:24`.
- **Scenario:** The pre-launch report and review will check: the SEND_SMS Permissions Declaration (exception: task automation / scheduled SMS), the REQUEST_IGNORE_BATTERY_OPTIMIZATIONS acceptable-use justification, and that the Data-safety answers match #2/#3 after they're fixed. Removing `FOREGROUND_SERVICE` (`:38`) is safe: expedited work is used only on API 31+ (`SmsDeliveryPolicy.kt:79-82`, `SmsWorker.kt:65`), where it runs through JobScheduler with no foreground service. So no FGS-type declaration is needed.
- **Fix:** No code change. Confirm the declarations before promoting to production.

## Checked, OK (no finding)
- **R8 and WorkManager:** WorkManager stores the worker class name in its DB, so renaming it between versions would orphan queued work. `work-runtime`'s consumer rules keep `ListenableWorker` subclasses by name, so `SmsWorker` keeps its name.
- **R8 and components:** Receivers and activities are kept through AAPT's manifest rules. Every PendingIntent is explicit (`Intent(ctx, X::class.java)`) and `FLAG_IMMUTABLE`.
- **Enum names in storage:** none. `frequency`/`periodUnit` are String constants, and the sort enums aren't saved. Nothing uses reflection, `valueOf` or `Class.forName`. Parcelize classes are passed only within the app.
- **Package visibility (Android 11+):** settings deep-links use `startActivity` wrapped in `try/catch ActivityNotFoundException/SecurityException` (`SettingsIntents.kt:61-70`) and never `resolveActivity`, so no `<queries>` are needed. The `SENDTO smsto` query covers the fallback notification. `IntentCompat.createManageUnusedAppRestrictionsIntent` is inside try/catch.
- **Manifest:** only the launcher activity is exported. All receivers are `exported=false`, and their system broadcasts still arrive. Each BootReceiver action has its own filter.
- **Room:** `exportSchema = true` and `room.schemaLocation` are set. Destructive fallback is limited to v1-6 and downgrade.
