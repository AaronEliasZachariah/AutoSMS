# AutoSMS: Play SMS permission policy audit and resubmission pack

Date: 19 Dec 2026. App: com.elias.autosms ("AutoSMS: Text Scheduler").
Trigger: the 1.9 (code 11) appeal was denied on 19 Dec 2026. Reason given: "SEND_SMS declared as Device Automation does not match core functionality; the video does not show the core functionality".

Sources read: `notes/play-status.md`, `notes/strategy.md`, `notes/ops-log.md`, `notes/play-release-1.8-log.md`, `work/listing-1.8-resubmit.txt`, `work/release-notes-1.9.txt`, `work/pr-1.9-body.md`, `work/video/cap*.txt` (captions of the current declaration video), and in the repo (`review-wt` @ ddc477b): `ui/PermissionDisclosureActivity.kt`, `res/values/strings.xml`, `layout/activity_permission_disclosure.xml`, `AndroidManifest.xml`, `ui/MainActivity.kt` and `ui/SmsPermissionGuideSheet.kt`.
The Play policy content below comes from my own knowledge of the SMS & Call Log Permissions policy (support.google.com/googleplay/android-developer/answer/10208820). I did not re-fetch it this session, so check the exact wording against the Console dropdown before submitting.

---

## 0. Diagnosis: why 1.8 passed and 1.9 keeps failing

| | 1.8 (code 10), **approved, published 14 Dec** | 1.9 (code 11), **rejected 16 Dec, 17 Dec; appeal denied 19 Dec** |
|---|---|---|
| Declaration | Device automation | Device automation (unchanged) |
| Video | `autosms-declaration-demo.mp4` (Feb 2026 recording, 73 s, single recipient, captions added) | same video |
| Listing | `listing-1.8-resubmit.txt` | same listing |
| What changed | n/a | **Groups**: "Save named groups of people, like Staff or Customers, and text the whole group at once", `{name}` merge, "heads-up before sending to more than 30 people", pause between messages, premium review prompt |

The declaration, video and listing were identical across both versions. The only change was the app, plus release notes that describe it as **"text the whole group at once"** to **"Customers"** with **mail-merge** and **30+ recipient** warnings. Our marketing angles say the same thing (social-v2/v3: clinic no-shows, cafe, tradie, "business UGC"). To a reviewer this reads as **bulk / marketing SMS**, which is not Device automation and is not a permitted use at all. Two things follow:

* The core feature the reviewer sees (group/bulk texting) doesn't match the declared use, so "permissions do not match core functionality".
* The video is a 10-month-old single-recipient recording that never shows the 1.9 app or how groups behave, so "video does not show the core functionality".

Resubmitting the same video and listing a third time will fail. The fix has to change three things at once: **(a)** a fresh video recorded on the build being submitted, **(b)** listing and release notes that frame groups as *recipients of a user-triggered automation* rather than a broadcast tool, and **(c)** small in-app wording changes so what the reviewer sees in the app matches (a) and (b).

A second risk, which wasn't in the build Google reviewed but **is in HEAD** (commit 33f3347, so 1.9.3+): `SmsPermissionGuideSheet.sendTestSms()` sends an SMS **immediately, on a button tap, with no trigger**. That is manual sending through SEND_SMS, outside Device automation. A reviewer who finds "Send a test text" has a valid reason to reject. See §5.

---

## 1. Core-use declaration choice

**Choose: Device automation.** Do not switch.

| Candidate | Fit | Why |
|---|---|---|
| **Device automation** | **Best (only viable)** | Policy text (from memory): *"Apps that enable the user to automate repetitive actions across multiple areas of the OS, based on one or more conditions (triggers) set by the user."* AutoSMS is a user-set trigger (date/time/repeat rule) → automatic action (send SMS + notify). This is the category Tasker, Auto Text (com.hnib.smslater, 1M+) and Auto Message (heavenecom, 1M+) are approved under, and **AutoSMS 1.8 itself was approved under it on 14 Dec 2026**. Switching away would throw out a precedent we already hold. |
| "Scheduled SMS" | **Does not exist** | Play has no scheduled-SMS exception. If you describe the app *only* as "a text scheduler", the reviewer has nothing in the exceptions list to match it to. Always phrase scheduling as **trigger → automated action**. |
| SMS-based money management | **No** | For apps that read incoming bank/transaction SMS to track spending or budgets (READ_SMS/RECEIVE_SMS). AutoSMS sends only and has nothing to do with finance. Declaring this would be a misrepresentation and would get rejected or flagged. |
| SMS-based financial transactions | No | For payment apps that send short-code SMS to complete transactions. Not applicable. |
| Default SMS handler | No | Would require a full messaging client (inbox, receive SMS/MMS). Rejected in strategy §5B. |
| Other exceptions (backup & restore, caller ID/spam, companion apps, cross-device sync, enterprise CRM/archive, in-vehicle, safety/emergency, carrier services, proxy calls) | No | None describes what the app does. |

**Known weak point to defend against.** The definition says "across multiple areas of the OS". The app automates one action (SMS) plus a notification. Peers get approved anyway, but the form and listing should use the policy's own words ("conditions (triggers) set by the user", "automate a repetitive action") and list the trigger types explicitly: date, time, repeat rule, and "send if missed" after reboot or delay.

**What must never appear** in the listing, release notes, screenshots, video or app: "bulk SMS", "marketing", "broadcast", "blast", "campaign", "customers/clients" as a sending audience, "promotions", "mass text". Groups are "a saved list of recipients for an automation".

---

## 2. Permissions Declaration Form answers

Path: Play Console → App content → Sensitive app permissions → **SMS and Call Log permissions** → Manage.

**Permissions requested:** SEND_SMS only. Do **not** tick READ_SMS, RECEIVE_SMS, RECEIVE_MMS, RECEIVE_WAP_PUSH, WRITE_SMS or any Call Log permission. The merged manifest has none of them; verify this on the AAB you upload with `aapt2 dump permissions` or the App bundle explorer.

**Is the app the default SMS / Phone / Assistant handler?** No.

**Core functionality / exception:** **Device automation**.

**Describe the core functionality (449 characters, limit 500):**

> AutoSMS automates sending SMS. The user creates an automation: recipient(s), message text and a trigger they set (date, time and repeat rule: once, hourly, daily, weekly, monthly, yearly or custom). When the trigger is reached, AutoSMS sends the SMS in the background via SEND_SMS, with no further user action and without the app open, then notifies the user. SEND_SMS is used only for automations the user created and enabled. No READ/RECEIVE SMS.

**How is the permission used / step-by-step instructions for the reviewer.** Paste this into the usage or instructions field. If the form has only one free-text box, put it in the App access → "Instructions" field as well.

> No login or account is needed.
> 1. Open AutoSMS. The first screen explains that the SMS permission is used only to send automations the user sets up. Tap Continue, then Allow on the Android dialog.
> 2. Tap + (New schedule).
> 3. Recipient: tap the contact icon and pick a contact, or type a phone number (e.g. your own test phone).
> 4. Message: type any text, e.g. "Automated test from AutoSMS".
> 5. Trigger: set Date = today and Time = 2 minutes from now. Repeat = Daily (optional).
> 6. Tap Save. The schedule card shows "Next: <time>". Press Home or lock the phone. No further action is needed.
> 7. When the trigger time arrives, AutoSMS sends the SMS automatically in the background. A "Sent" notification appears, and the recipient receives the SMS. With Repeat = Daily the card then shows the next trigger, tomorrow at the same time.
> 8. Optional: Tap Not now on the first screen instead of Continue. The app then never sends SMS itself; at the trigger time it shows a notification that opens the default SMS app pre-filled so the user can send it manually.
> SEND_SMS is used only in step 7. The app does not read, receive or store incoming SMS, and has no INTERNET permission.

**Video link:** the new recording from §3, uploaded to **YouTube as Unlisted**. A Drive link works only if it is "Anyone with the link" and plays without sign-in; YouTube is more reliable for reviewers. Replace the old Drive link (`1uqULcSi…`). Don't reuse it.

**After the denied appeal, resubmit rather than appeal again.** Upload a new build (1.9.x with a higher versionCode) that includes the §5 changes, update the declaration (new video plus the text above), update the listing and release notes (§4), then submit all of these together as one review submission.

---

## 3. Shot list: 45–55 s screen recording

**Setup before recording**
* Use the **exact build being submitted**, installed fresh (uninstall first, so the disclosure and system dialog appear).
* Turn on Android's built-in screen recorder, with "Show touches" on.
* Use a phone with a working SIM. A second phone, "Phone B", is the recipient. If you can't use a second phone, send to your own number; the SMS then arrives in Google Messages on the same device, and that still works.
* Save Phone B as a contact named **"Test phone"** so no real number is readable. Blur any number that shows anyway.
* Keep the status bar clock visible the whole time. It proves the time passing with no user action.
* Turn on Do Not Disturb exceptions for AutoSMS, or simply leave DND off, so the "Sent" notification is visible.
* Portrait orientation, no music. Optional captions: small text at the top edge, never covering the UI. Use the words **"trigger"** and **"automatically"**.

| # | Time | What to tap | What must be visible on screen | Optional caption |
|---|---|---|---|---|
| 1 | 0–3 s | Launcher → tap AutoSMS icon | App icon + name; app opens | "AutoSMS: SMS automation" |
| 2 | 3–9 s | (scroll slowly) → **Continue** | The in-app SMS disclosure, full text readable for about 3 s | "Disclosure shown before permission" |
| 3 | 9–12 s | **Allow** | Android system dialog "Allow AutoSMS to send and view SMS messages?" | — |
| 4 | 12–16 s | Tap **+** | Empty main screen → "New schedule" screen | "Create an automation" |
| 5 | 16–21 s | Contact icon → pick **Test phone** | Recipient field shows "Test phone" | "Recipient" |
| 6 | 21–25 s | Type "Automated test from AutoSMS" | Message field | "Message" |
| 7 | 25–33 s | Time → set **current time + 1 min**; Repeat → **Daily** | The trigger section (date, time, repeat) clearly visible; status bar clock visible for comparison | "Trigger set by user: 10:31, repeats daily" |
| 8 | 33–36 s | **Save** | Schedule card on main screen: "Test phone · 10:31 · Daily · Next: today 10:31", toggle ON | "Automation saved" |
| 9 | 36–39 s | Press **Home** (optionally lock the screen) | Home screen with clock 10:30. The app is not in the foreground | "No further user action" |
| 10 | 39–42 s | *(cut while waiting; keep the clock visible on both sides of the cut)* | Clock changes 10:30 → 10:31 | "Trigger reached: 10:31" |
| 11 | 42–46 s | none, then pull down the notification shade | The **"Sent to Test phone"** notification from AutoSMS appears **without any tap** | "AutoSMS sends the SMS automatically" |
| 12 | 46–51 s | Open Messages (or show Phone B) | The SMS "Automated test from AutoSMS" **received** in Phone B's Messages (or the outgoing bubble in this phone's Messages thread), with timestamp 10:31 | "SMS delivered" |
| 13 | 51–55 s | Back to AutoSMS | Card now shows "Next: tomorrow 10:31" | "Repeats on its trigger" |

**Don't show:** Groups, the 30+ warning, `{name}` merge, "Send a test text", Settings/battery screens, premium or review prompts, ads, or any real phone numbers. The video is meant to prove one thing only: **user-set trigger → automatic SEND_SMS → SMS arrives**.

Notes:
* A single hard cut during the wait (shot 10) is fine as long as the clock is visible. Better still, set the trigger 1 minute ahead and record the wait uncut while on the home screen. Then the whole video is continuous and nobody can accuse it of being staged.
* If Phone B is a separate device, film it with a second camera or hold it next to the screen. A screen recording of Phone B joined straight after shot 11, also showing the clock, works too.
* The finished video should be **≤60 s**. The current one is 73 s.

---

## 4. Play listing edits

**Title (optional, 28/30):** `AutoSMS: Auto Text Scheduler`. If you'd rather not touch ranking, keep the current title. The short and full descriptions matter more.

**Short description (77/80):**

> Automate texts: set a date, time & repeat, and AutoSMS sends the SMS for you.

**Full description (replace the whole text):**

```
AutoSMS automates sending text messages (SMS). You set the trigger – a date, a time and an optional repeat rule – and when that trigger is reached, AutoSMS sends your SMS automatically, on your behalf, without you opening the app.

Based on one or more conditions (triggers) that you set, AutoSMS uses the SMS permission to send your automated text messages, and it is used only for this purpose.

How an automation works
1. Choose who: pick a contact, type a number, or choose a saved list of people.
2. Write the message.
3. Set the trigger: date, time and repeat – once, hourly, daily, weekly, monthly, yearly or a custom interval.
4. Save. When the trigger is reached, AutoSMS sends the SMS automatically and notifies you that it was sent. Repeating automations then wait for their next trigger.

Automate repetitive texts
• Birthday and anniversary texts that go out every year
• A weekly "running late / on my way" or check-in text to family
• Recurring reminders for rent, bills, medication or appointments
• Texting someone in another time zone at a sensible hour
• The same weekly reminder to your team, sent as an individual text to each person

Reliable triggers
• Uses exact alarms so texts go out on time
• "Send if missed": if your phone was off at the trigger time, the text is sent as soon as it's back on
• Pause, edit or delete any automation at any time
• Optional notification each time a text is sent

Permissions – what and why
• SMS (send only): to send the automated texts you set up, at the trigger you chose. AutoSMS does not read, receive or store your messages.
• Alarms & reminders: to fire your trigger at the exact time.
• Notifications: to tell you when a text was sent, or remind you if it couldn't be.
• Contacts are never read in bulk: you pick a contact with Android's own picker and AutoSMS only receives that name and number.

Privacy
No account, no ads, no servers and no internet access. Your automations stay on your device. The only thing that leaves your phone is the SMS you scheduled, sent through your carrier.

If you prefer not to grant the SMS permission, AutoSMS still works: at the trigger time it shows a notification that opens your SMS app with the message ready to send in one tap.

AutoSMS is for personal and team reminders you choose to send. It is not for bulk, marketing or unsolicited messages. Standard carrier SMS rates apply.
```

**Release notes for the resubmitted 1.9.x (en-AU, ≤500):**

```
New in 1.9
• Saved recipient lists: choose a list as the recipients of an automation. Each person receives their own individual text when the trigger is reached.
• Use {name} to add each person's first name.
• Lists show as a coloured tag on your automations.
• More reliable triggers: on-time sending, catch-up after reboot, clearer setup checks.
• Your existing automations are kept.
• Now requires Android 7.0 or newer.
```

**Other listing assets**
* **Screenshots.** Lead with (1) the Add/Edit screen showing the trigger section (date/time/repeat), (2) the main list showing "Next: …" on each card, (3) the "Sent" notification, (4) the disclosure screen. Remove or relegate any screenshot or feature graphic whose headline is about groups or "text your customers".
* **Promo video** (store listing, separate from the declaration video). Use the same §3 recording or remove it. Don't use the business or social ad creatives.
* **Category:** Communication (already changed in the 1.8 submission). Keep it.
* **Data safety:** "No data collected / shared" is accurate for this build (no INTERNET permission). Keep it, and don't ship the AI auto-reply build with this label.
* **Website and social (aeliasz.com/autosms, @autosmsapp).** Reviewers sometimes check the developer site. Clinic no-show / cafe / tradie "text your customers" content contradicts the declaration. Until 1.9 is approved, consider unlisting or reframing it as reminders and automations, not texting customers in bulk.

---

## 5. In-app changes reviewers expect

Ranked by impact on approval. None of these has been made: this audit is read-only.

1. **Remove or reroute "Send a test text"** (`SmsPermissionGuideSheet.kt` `sendTestSms()`, `buttonSendTestSmsNow`, strings `perm_guide_test_sms_*`).
   * The problem: an untriggered, user-tapped send through SEND_SMS is manual sending, which is not Device automation.
   * Option A: remove the immediate send and replace the button with **"Schedule a test in 1 minute"**. It creates a normal one-off schedule at now + 60 s, so the test goes through the real trigger → SmsWorker path. That is also a better health check.
   * Option B: use `ACTION_SENDTO` (the user taps Send in their SMS app).
   * Either is required before submitting any build based on HEAD.

2. **Disclosure wording.** Lead with automation and triggers. Current strings are good on privacy but say "permission to send SMS" first. Proposed:
   * `disclosure_title`: **"Allow AutoSMS to send your automated texts"**
   * `disclosure_body`: **"AutoSMS uses the SMS permission only to send the automated texts you set up. You choose the recipients, the message and the trigger – a date, time and repeat rule. When the trigger is reached, AutoSMS sends the SMS for you, even if the app is closed."**
   * `disclosure_point_send`: **"• SMS is sent only by automations you create, only while they are switched on, and only to the people you chose."**
   * Keep `disclosure_point_never_read`, `disclosure_point_no_data` and `disclosure_not_now_explainer` as they are. They are accurate: the manifest has no INTERNET or READ_CONTACTS permission.
   * Button: keep `disclosure_continue` as **"Continue"**. Don't change it to "Agree", and don't use pre-ticked consent.

3. **Ask in context.** Today the disclosure fires on first launch (`MainActivity.checkPermissions()`), before the user knows what an automation is. Reviewers respond better to it appearing when the user saves their first schedule.
   * Keep the first-launch disclosure, so the video stays as scripted.
   * Also show it from Save on the Add/Edit screen if permission is missing and the disclosure was dismissed. (The banner and setup flow already partly do this.)

4. **Make the trigger → action model visible in the UI.** This is the "in-app experience matches the declared use" criterion.
   * Add/Edit: label the date/time/repeat block **"Trigger"** (or "When to send automatically"), and the message block **"Action: send SMS"** / "Message to send".
   * Main empty state (`main_empty_subtitle`): **"Create an automation: choose who, what and the trigger (date, time, repeat). AutoSMS sends the SMS automatically."**
   * `title_add_schedule` / `title_edit_schedule`: "New automation" / "Edit automation" (or keep "schedule", but be consistent with the listing).

5. **Groups: reframe, don't remove.** The feature is fine as long as it reads as "recipients of an automation".
   * `groups_empty_subtitle`: "Save a list of people to use as recipients of an automation."
   * Drop "Staff or Customers" examples anywhere in the UI.
   * Keep the >30 recipient warning, but word it around carrier charges and limits only. It already is.
   * Consider a hard cap on group size (e.g. 50), stated in the listing as "not for bulk messaging". It's a cheap, visible anti-spam signal.

6. **Consistency checks before upload**
   * The merged manifest of the AAB lists only SEND_SMS from the SMS group. No INTERNET.
   * The privacy policy at aeliasz.com/autosms/privacy/ says: SEND_SMS is used only to send user-created automations, no SMS is read, and nothing is collected. It should not mention AI or Gemini for this build.
   * The premium/review prompt must not gate or interrupt the send flow shown in the video.

---

## Resubmission checklist
1. Implement §5.1 (required), §5.2 and §5.4 (strongly recommended), and bump the versionCode.
2. Record the §3 video on that build (≤60 s, continuous if possible) and upload it to YouTube as Unlisted.
3. Update the declaration (§2: Device automation, new description, steps, new video link).
4. Update the short and full description and the release notes (§4). Update or remove group-first screenshots and graphics.
5. Submit all changes together. If it's rejected again, appeal through the Policy status page, citing the 1.8 approval on 14 Dec 2026 under the same declaration and linking the new video.

## Open items / unverified
* I quoted the policy wording and exceptions list from memory. Confirm them against the Console dropdown and support article 10208820.
* I'm inferring that Groups/bulk framing triggered the rejection from the 1.8-vs-1.9 diff. Google's notices only say "listing/video don't match".
* It's not confirmed whether the reviewer exercised the app or only read the listing, release notes and video.
