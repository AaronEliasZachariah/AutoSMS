# Code review: Permission guide & Setup health (feat/1.9.3-sms-permission-guide)

Scope: utils/PermissionHealth.kt, utils/OemPermissionGuide.kt, utils/SettingsIntents.kt, ui/SmsPermissionGuideSheet.kt,
layout/sheet_sms_permission_guide.xml, layout/item_permission_step.xml, perm_guide_* strings. Read-only; nothing was edited.
OEM menu paths are checked against what I know of current firmware. Items marked "verify" still need a check on a real device.

No crashes found. Every settings intent goes through `tryStart` with fallbacks, binding access is null-guarded, and the hibernation intent has its exceptions caught.

---

### 1. SHOULD-FIX: Restricted-settings steps are in the wrong order. The ⋮ › "Allow restricted settings" item usually isn't there yet
`OemPermissionGuide.kt:90-115`, `strings.xml:311-314,320`
**Scenario:** The app was sideloaded on Android 13+. The sheet shows: 1 Open settings → 2 "Tap ⋮ › Allow restricted settings" → 3 Permissions › SMS › Allow. On Pixel, One UI 6/7, ColorOS/OxygenOS 14/15 and HyperOS, the ⋮ menu item only shows up **after** the user has tried to grant the blocked permission and seen the "Restricted setting" dialog. So step 2 fails for almost everyone. The fix only lives in a tip below the steps (`perm_guide_tip_restricted_retry`).
**Fix:** Put the steps in the real order when `includeRestricted` is true:
`OPEN_SETTINGS → TRY_SMS_FIRST ("Tap Permissions › SMS. You'll see 'Restricted setting'. Tap OK.") → RESTRICTED_* ("Go back to App info, tap ⋮ › Allow restricted settings, then confirm with your PIN or fingerprint.") → ALLOW_SMS → RETURN`.
Then drop `RESTRICTED_TRY_SMS_FIRST` from the tips. Update `OemPermissionGuideTest` to match.

### 2. SHOULD-FIX: "Restricted settings likely" fires for every non-Play installer
`PermissionHealth.kt:104-111`
**Scenario:** Restricted settings only applies to apps installed outside the session-based install flow, i.e. sideloaded through a browser, file manager or messenger. Installs from Galaxy Store, Xiaomi GetApps, OPPO/vivo/Honor app stores, Huawei AppGallery, Aurora and adb (installer = null) are **not** restricted. Today all of them are told to look for a menu item that never appears.
**Fix:** Treat known store installers (`com.sec.android.app.samsungapps`, `com.xiaomi.market`, `com.xiaomi.mipicks`, `com.heytap.market`, `com.oppo.market`, `com.bbk.appstore`, `com.huawei.appmarket`, `com.hihonor.appmarket`, `com.android.vending`, `com.google.android.packageinstaller` is NOT one) as not restricted. Treat a null installer (adb) as not restricted too. A better signal on API 33+: use `InstallSourceInfo.packageSource` (`PACKAGE_SOURCE_STORE` means not restricted; `PACKAGE_SOURCE_LOCAL_FILE`/`DOWNLOADED_FILE` means likely restricted). Also verify on a Pixel running Android 13/14 that SEND_SMS is gated at all. Enhanced Confirmation coverage of SMS permissions widened in Android 15. If 13/14 don't gate it, raise `API_RESTRICTED_SETTINGS` for this check to 35.

### 3. SHOULD-FIX: A dismissed permission dialog is treated as a permanent denial, so the sheet sends users to Settings too early
`SmsPermissionGuideSheet.kt:66-85`, `PermissionHealth.kt:131-134`
**Scenario:** On Android 11+, tapping outside the dialog or pressing Back returns `granted=false`, but `shouldShowRequestPermissionRationale` stays **false** because it never counted as a denial. The code still calls `setSmsPermissionDenied()`. Then `wasDenied && !rationale` makes `isSmsPermanentlyDenied` true, and the user gets the Settings-steps screen even though the system prompt would still appear.
**Fix:** Before calling `launch()`, record `val rationaleBefore = shouldShowRequestPermissionRationale(...)`. In the callback, only mark the permission as permanently denied when `!granted && !rationaleAfter && (rationaleBefore || deniedCount >= 2)`. Otherwise set `softDeniedOnce = true`. Store a denial counter in AppPrefs instead of a single boolean.

### 4. SHOULD-FIX: The OEM battery and autostart advice can't be acted on from the sheet
`SmsPermissionGuideSheet.kt:204-207, 402-407`, `SettingsIntents.kt:45-50`
**Scenario:** The Battery row text says things like "enable Autostart", "add to Never sleeping apps" or "Auto-launch". But "Allow" fires `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, which is a yes/no system dialog and never opens App info. Once the user accepts, the row shows "Unrestricted ✓" and the button disappears. On Xiaomi, OPPO, OnePlus, vivo and Honor, the step that actually matters (Autostart / Auto-launch) is then out of reach. The row also looks "healthy" while autostart is still off.
**Fix:** When `oem != PIXEL/GENERIC/MOTOROLA`, keep a secondary text button "Open app info" (`SettingsIntents.openAppDetails`) visible after the battery check passes. Change the copy to "Battery: Unrestricted ✓. Also turn on Autostart in App info."

### 5. SHOULD-FIX: The vivo and realme headers are out of date or missing
`strings.xml:301,303`
**Scenario:** vivo moved global phones from Funtouch OS to OriginOS starting with OriginOS 5/6 (2024-25), and iQOO is also mapped to VIVO. realme is mapped to OPPO, but the header says "Oppo (ColorOS)", which is confusing on realme UI.
**Fix:** `perm_guide_oem_vivo` = "Steps for vivo / iQOO (OriginOS / Funtouch OS)". `perm_guide_oem_oppo` = "Steps for OPPO / realme (ColorOS / realme UI)". `perm_guide_oem_huawei_honor` = "Steps for Huawei / Honor (EMUI / MagicOS)".

### 6. SHOULD-FIX: The vivo battery hint names a menu that doesn't exist
`strings.xml:327`
**Scenario:** Funtouch OS 14 and OriginOS 4/5 have no "Battery › Unrestricted". The setting is App info › Battery › "Allow high background power consumption" (older builds: "Background power consumption management › Allow"). Autostart is under i Manager › App manager › Autostart, not in App info.
**Fix:** "Battery › allow high background power use, and turn on Autostart (i Manager › Apps)."

### 7. SHOULD-FIX: The Samsung battery hint is long and only partly right on One UI 6/7
`strings.xml:324`
**Scenario:** One UI 6/7 App info › Battery offers Unrestricted / Optimized / Restricted. "Never sleeping apps" is somewhere else (Settings › Battery › Background usage limits). Once Unrestricted is set, One UI already leaves the app out of sleeping-app rules, so the second half mostly adds noise.
**Fix:** "App info › Battery › Unrestricted. If texts are late, also add AutoSMS to Never sleeping apps (Settings › Battery › Background usage limits)." Or just keep the first sentence.

### 8. SHOULD-FIX: The restricted-settings explainer overstates the rule
`strings.xml:260`
**Scenario:** The copy says "Android blocks SMS for apps installed outside Google Play". That's wrong for Galaxy Store and other store installs (see #2). It also reads like an accusation that could push users to uninstall.
**Fix:** "Android adds an extra step for apps installed from a downloaded file. Allow restricted settings once, then turn on SMS."

### 9. NIT: The OPPO/OnePlus battery hint doesn't match ColorOS/OxygenOS 14-15 wording
`strings.xml:326`
**Scenario:** On ColorOS 14/15 and OxygenOS 14/15, App info › Battery usage shows the toggles "Allow background activity" and "Allow auto launch". The "Unrestricted" label doesn't appear there, and the slash makes the copy hard to read.
**Fix:** "Battery usage › turn on Allow background activity and Allow auto launch."

### 10. NIT: The Xiaomi restricted step is hedged and too long
`strings.xml:312`
**Scenario:** On HyperOS 1/2 (Android 14/15), the item is under ⋮ in App info. On MIUI 14 it was near the bottom of App info. The current sentence asks the user to try both in one line.
**Fix:** "Tap ⋮ (top-right) › Allow restricted settings. On older MIUI, scroll to the bottom of App info." Once #1 is applied, add "after trying SMS once".

### 11. NIT: "›" breadcrumbs read badly with TalkBack, and the step rows don't group for accessibility
`strings.xml:311-321`, `item_permission_step.xml:2-10`
**Scenario:** TalkBack reads "›" as "right-pointing angle quotation mark". The number badge and the step text are also announced as separate items.
**Fix:** Set `android:importantForAccessibility="no"` on the number badge and `android:screenReaderFocusable="true"` on the row root. In code, set the row `contentDescription` to "Step N: …" with "›" replaced by ", then ".

### 12. NIT: Play-policy wording risk around battery-optimisation use
`SettingsIntents.kt:45-50`, manifest `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
**Scenario:** Play only allows the direct `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dialog for acceptable use cases. A scheduled-SMS app is defensible, but reviewers look for justification in the listing and permission declaration. The in-app copy (`perm_guide_battery_prompt_body`) already explains the reason, which is good.
**Fix:** Keep the prompt opt-in only (no auto-launch on first run). Make sure the Play Console permission declaration and the Data safety form describe "send user-scheduled texts at the exact time". Alternatively, open `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` (the list screen) first; that one needs no declaration.

---
**Checked and fine:** hibernation status-code mapping (matches androidx constants 2-5); exact-alarm and notification intents with fallbacks; Pixel (Android 14-16) and Samsung, ColorOS, OxygenOS and MagicOS "Permissions › SMS › Allow" paths; Xiaomi "App permissions" label; OEM detection order (OnePlus before OPPO, realme→OPPO, iQOO→vivo, POCO/Redmi→Xiaomi); `deliverResult` called once; fragment-result and dismiss handling.
