# Copy & notifications review: AutoSMS (feat/1.9.3-sms-permission-guide @ ddc477b)

Scope: `res/values/strings.xml`, `utils/SmsFallbackNotifier.kt`, `worker/SendNotificationPolicy.kt`, `ui/PermissionDisclosureActivity.kt` + `activity_permission_disclosure.xml`, `dialog_review_prompt.xml`.
Audience: busy, non-technical small-business owners. This was a read-only review; no files were changed.

Paths below are relative to `app/src/main/`.

---

## BLOCKER

### 1. The disclosure says SMS is only sent for schedules, but the test-text tool sends right away
`res/values/strings.xml:99-100` (`disclosure_body`, `disclosure_point_send`) and `:302-305` (test text tool)
**Scenario:** The disclosure says "Messages are sent only for schedules you create, and only while they are switched on." But Setup health → "Send a test text" (`SmsPermissionGuideSheet`) sends an SMS straight away, outside any schedule. A Play reviewer comparing the disclosure to the app's behaviour will see the mismatch. Under the SMS policy (Device Automation exception) the prominent disclosure has to cover every use of the permission.
**Fix:** Mention the test text in the disclosure:
- `disclosure_point_send`: "• Texts are sent only for schedules you create and switch on, or when you tap \"Send a test text\" in Setup health."
- `disclosure_body`: "AutoSMS uses the SMS permission to send the texts you schedule. When the date and time you chose arrives, AutoSMS sends your text to the people you picked, even if the app is closed."

### 2. The "Not now" promise is false when notifications are off or the group is large
`strings.xml:103` (`disclosure_not_now_explainer`), `:110` (`reminder_mode_body`); code: `SmsFallbackNotifier.kt:113-116`, `:124-145`
**Scenario A:** On Android 13+ with notifications denied (or notifications turned off on any version), `notifyDue` returns false. No reminder appears and the scheduled text is silently never sent, even though the copy said "AutoSMS will remind you".
**Scenario B:** For more than 20 recipients, `SummaryOnly` opens the main screen, not the SMS app. Nothing is "ready to send in one tap".
**Fix (copy):** "If you choose Not now, AutoSMS can't send texts by itself. Instead, when a text is due you'll get a notification (notifications must be allowed). Tap it to open your messaging app with the text ready to send. For groups of more than 20 people, you'll need to turn on automatic sending."
**Fix (code):** When notifications are blocked in reminder mode, show a main-screen banner ("Notifications are off, so you won't be reminded about due texts").

### 3. The "Sent" confirmation shows the raw `{name}` placeholder
`SmsFallbackNotifier.kt:268`
**Scenario:** A group schedule's message is "Hi {name}, your table is booked". After a successful send, the confirmation body reads "Hi {name}, your table is booked". It looks like that's what customers received, and an owner may think the merge tag failed.
**Fix:** For group schedules use `schedule.messageFor(sent.firstOrNull()?.name)`. Or drop the message and show `context.getString(R.string.send_progress_done_all, sent.size)` plus the names.

---

## SHOULD-FIX

### 4. The "permanently denied" hint is cut off and gives the wrong path
`strings.xml:106` (`disclosure_open_settings_hint`); `PermissionDisclosureActivity.kt:79-80`
**Scenario:** On Android 12+, toasts show at most 2 lines, so this ~110-character hint gets truncated. It also says "Settings › Permissions › SMS", but `openAppDetails` already lands on App info. On a sideloaded Android 13+ install, the SMS toggle is greyed out until "Allow restricted settings" is enabled, and the toast doesn't mention that.
**Fix:** Shorten it to "Tap Permissions › SMS › Allow" (App info is already open). Better still, route to the `SmsPermissionGuideSheet` steps instead of using a Toast.

### 5. The disclosure title focuses on the permission, not the benefit
`strings.xml:98`
**Scenario:** Play reviewers and users should see why the permission is needed. "AutoSMS needs permission to send SMS" is the generic wording Play often flags as weak disclosure.
**Fix:** "Let AutoSMS send your scheduled texts"

### 6. Failure alerts use technical jargon
`strings.xml:128-133`, `:135`, `:310`, `:313`
"radio is off", "Android SMS rate limit", "short code", "Fixed Dialing Numbers", "No delivery confirmation from the radio" mean nothing to a café owner.
**Fix:**
- `_radio_off`: "Couldn't send to %1$s. Airplane mode is on or mobile network is off."
- `_limit`: "Couldn't send to %1$s. Your phone paused sending because too many texts went out at once. Try again in a few minutes."
- `_short_code`: "Couldn't send to %1$s. Your phone or carrier blocks texts to short numbers like this one."
- `_fdn`: "Couldn't send to %1$s. Your SIM only allows texts to approved numbers (Fixed Dialing). Check your SIM settings."
- `send_unconfirmed_notification_title`: "Not sure it sent: %1$s"
- `send_unconfirmed_notification_text`: "Your phone didn't confirm this text went out. Check your messaging app. Your phone may have asked you to approve it."
- `perm_guide_test_sms_limit`: "Couldn't send: too many texts sent recently. Try again in a few minutes."

### 7. The notification promises "delivery confirmations" that the app can't show
`strings.xml:291` (`perm_guide_extra_notifications_desc`), `:133`
**Scenario:** The app tracks only the sent result; there's no delivery-report handling (no `deliveryIntent`). Owners will assume "Sent" means the customer received it.
**Fix:** "Get notified when texts are sent or fail". In `:133`, replace "delivery confirmation" with "send confirmation" (see #6).

### 8. "Texting is off" banner says texts "can't send", which isn't true in reminder mode
`strings.xml:257`
**Scenario:** With SMS permission off, reminder mode still posts tap-to-send notifications. The banner is a comma splice and contradicts the "Reminder mode" banner (`:109-110`).
**Fix:** "Scheduled texts won't send automatically. You'll get a reminder to send each one yourself."

### 9. The same thing goes by four different names
`strings.xml:98, 106, 109-111, 256, 264, 268, 273, 288`
"SMS permission", "automatic sending", "Texting", "Reminder mode" and "Allow texting" all mean one switch. One screen says "Turn on texting" and another says "Turn on automatic sending" for the same action.
**Fix:** Pick one: **"Automatic sending"** (on/off), and keep "SMS permission" only where you quote Android's own Settings labels.
- `sms_off_banner_title` → "Automatic sending is off"
- `fallback_notification_turn_on_texting` / `perm_guide_title` / `reminder_mode_enable` → "Turn on automatic sending"
- `perm_guide_allow_cta` → "Allow"
- `fallback_notification_subtext` → "Automatic sending is off"
- `fallback_summary_only_text` → "…Turn on automatic sending to text large groups."

### 10. "Message to N people is ready" for large groups, but tapping it opens nothing ready
`strings.xml:139-140`; `SmsFallbackNotifier.kt:125-136`
**Scenario:** With more than 20 recipients, the content intent opens the main list. There's no compose screen and no way to send.
**Fix:**
- Title: "Text to %1$d people is due"
- Text: "Can't prepare %1$d separate texts from a notification. Turn on automatic sending, or send it from your messaging app."
- Make the main tap action open the guide (`turnOnTextingIntent`).

### 11. "schedule(s)" and other hand-made plurals
`strings.xml:200`, `:195-197`, `:241`, `:139`, `:148` ("about 1 min")
**Fix:** Use `<plurals>` (for example `group_delete_schedules`: one "1 schedule uses this group…", other "%d schedules use this group…"). Do the same for member counts and `send_progress_title_eta` ("about %d minute(s)" → plurals).

### 12. Inconsistent naming for the core object: schedule, SMS, message, text
`strings.xml:4, 51-52, 75, 169-172, 189`
"Add AutoSMS Schedule", "SMS schedule for %s", "Scheduled messages", "Add a scheduled SMS", "text several people" all appear for the same thing. Mixing "SMS", "message" and "text" reads as different features.
**Fix:** Use **"scheduled text"** for the item and "text" as the verb.
- `title_add_schedule` → "New scheduled text"
- `title_edit_schedule` → "Edit scheduled text"
- `delete_schedule_confirm` → "Delete the scheduled text to %s?"
- `main_fab_add` → "New scheduled text"
- `main_empty_title` → "No scheduled texts yet"
- Also remove the duplicate `title_activity_add_edit_schedule`.

### 13. The test text claims to test scheduling, but it doesn't
`strings.xml:305`
**Scenario:** The test sends immediately. It proves SMS works, not that alarms or battery settings let scheduled texts fire. That gives false reassurance on Xiaomi/Oppo, where background limits are the real problem.
**Fix:** "AutoSMS test text: your phone can send texts automatically."

---

## NIT

### 14. "Send late if missed" subtitle is a sentence fragment
`strings.xml:83`
**Fix:** "If your phone was off or asleep at the scheduled time, send the text as soon as possible (within the limit below)."

### 15. Mixed UK and US spelling
`strings.xml:70` ("optimise", "Battery Optimization"), `:193` "Colour", `:347` "optimize", `:83` "optimization"
**Fix:** Pick one locale (UK matches "Colour" and "favour") and apply it everywhere. Keep Android's own Settings labels exactly as each OEM shows them.

### 16. Title Case and sentence case are mixed
`strings.xml:4, 18, 42-48, 51, 69, 74, 78` ("Select Time", "Sort By", "Delete Schedule", "One Time") against "Select time" (`:58`) and others.
**Fix:** Use sentence case throughout, per Material 3: "Sort by", "Delete scheduled text", "One time".

### 17. `appbar_scrolling_view_behavior` is a class name inside translatable strings
`strings.xml:5`
**Fix:** Add `translatable="false"` (likewise `app_name` and `title_activity_main`) so translators and lint don't touch it.

### 18. Review card: asks for two things and stresses "solo passion project"
`strings.xml:244-245`; `dialog_review_prompt.xml`
"rate it **and** send feedback" asks for two actions. Owners are more likely to act on a single, clear one.
**Fix:** "Enjoying AutoSMS? A quick rating helps a lot. I'm a solo developer and read every review." Make sure no reward is implied (it isn't now; keep it that way for Play's review policy).

### 19. Progress ETA uses a comma splice and wrong tense
`strings.xml:148`
**Fix:** "Sending to %1$d people (about %2$d min)"

### 20. Channel names don't match the rest of the copy
`strings.xml:114, 120, 122, 145`
Users manage these names in system Settings, so they should match the in-app terms (#9 and #12).
**Fix:** "Texts to send yourself", "Sent confirmations", "Send problems", "Sending progress".
