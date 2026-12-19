# Code review: Groups + Create/Edit Schedule UI (read-only)

Checkout: review worktree at 3f38a59 (branch feat/1.9.3-sms-permission-guide per brief). Files: ui/GroupsActivity.kt, ui/AddEditScheduleActivity.kt, viewmodel/AddEditScheduleViewModel.kt, data/{ContactGroup,GroupDao,GroupResolver,MergeTags}.kt, the four listed layouts, plus SmsSchedule.recipients()/packRecipients, the Manifest entries and the strings they use.

Background: both activities declare `configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden"`, so **plain rotation does not recreate them**. The activity is still recreated when the dark/light theme (uiMode) changes, the locale or font size changes, density changes, or the process dies while the app is in the background. Findings 2 and 3 are about those cases.

---

## 1. BLOCKER: Tapping Save twice creates two identical schedules, so every SMS goes out twice
`ui/AddEditScheduleActivity.kt:279`, `:551-654`; `viewmodel/AddEditScheduleViewModel.kt:28-42`
**What happens:** the user taps Save twice quickly, or taps once and taps again because the DB/WorkManager write is slow. Each tap runs `saveSchedule()` → `persist()` → `viewModel.insertSchedule()`. `finish()` only runs once `saveResult` posts Success, and that happens after the async insert. Nothing disables the button and the VM doesn't drop a second call. Result: two rows and two WorkManager jobs, and each recipient gets the text twice. With more than 30 recipients, two "many recipients" dialogs can stack and both can be confirmed.
**Fix:** guard it in the VM so it also covers the dialog path:
```kotlin
private var saving = false
fun insertSchedule(s: SmsSchedule) { if (saving) return; saving = true; viewModelScope.launch { try { … } finally { saving = false } } }
```
(do the same in `updateSchedule`). In the activity, also set `binding.buttonSave.isEnabled = false` in `persist()` and set it back to `true` in the `SaveResult.Error` branch.

## 2. SHOULD-FIX: Picked date and time are not saved; after recreation the schedule silently uses "now"/today (edit mode: the old values)
`ui/AddEditScheduleActivity.kt:97-108`, `:207-217`, `:367-370`, `:923-946`
**What happens:** the user picks Tue 08:00 and then switches to dark mode from quick settings, changes font size, or goes to the contacts/permission screens and the process is killed. `onCreate` → `setupViews()` resets `selectedHour/Minute` to the current time and `selectedDateMillis` to today. In edit mode `handleIntent()` then puts back the *stored* schedule's time and date, discarding the edit. `onSaveInstanceState` saves recipients, group and options, but not `selectedHour`, `selectedMinute` or `selectedDateMillis`. The text fields show the new values and nothing tells the user, so Save stores the wrong send time. `pendingSchedule`/`pendingRecipientCount` (`:107-108`) are also lost, so after granting SMS permission in the guide sheet nothing is saved and the user has to tap Save again. The Material time/date picker listeners (`:454`, `:516`) are lambdas and are not re-attached to the restored dialog fragments, so a picker that was open during recreation does nothing when confirmed.
**Fix:** save `STATE_HOUR`, `STATE_MINUTE` and `STATE_DATE` in `onSaveInstanceState`. Restore them in `onRestoreInstanceState`, which runs after `handleIntent`, then call `updateTimeDisplay()` and `updateDateDisplay()`. Better: move these fields and `pendingSchedule` into the ViewModel with `SavedStateHandle`. In `onCreate`, re-attach listeners with `(supportFragmentManager.findFragmentByTag("TIME_PICKER") as? MaterialTimePicker)?.addOnPositiveButtonClickListener{…}`, and do the same for `"DATE_PICKER"`.

## 3. SHOULD-FIX: The group editor sheet throws away the whole draft (name, colour, every member) on swipe-down, back, tap outside or recreation, with no prompt
`ui/GroupsActivity.kt:145-152`, `:186-235`, `:313-318`, `:92-97`
**What happens:**
- (a) The user adds 20 people and then swipes the sheet down, perhaps by accident while scrolling the member list, or presses Back. The `BottomSheetDialog` is cancelable by default and all draft state lives in local variables, so everything is gone.
- (b) The user taps "Add from contacts", and in the contacts app the theme or font changes or the process dies. On return, `onDestroy` has already dismissed the sheet and set `pendingSheetContactHandler = null`, so the picked contact is silently ignored (`:128`) and the draft is lost.

**Fix:** keep the draft (name, colour, members, `originalMemberIds`, `existing?.id`) in a small ViewModel with `SavedStateHandle`, and re-open the sheet in `onCreate` if a draft exists. Set `sheet.setCancelable(false)` (or a `behavior` callback) while the draft is dirty and show a "Discard changes?" dialog on swipe/back/Cancel. If there is no editor draft when a picked contact comes back, show a toast instead of dropping it.

## 4. SHOULD-FIX: Group save is not atomic; a failure or retry leaves half-saved or duplicate groups
`ui/GroupsActivity.kt:283-310`; `data/GroupDao.kt`
**What happens:** in create mode the code runs `insertGroup` and then N separate `insertMember` calls in `lifecycleScope`. If a member insert throws, `catch` re-enables Save. The user taps Save again, `existing == null` is still true, and a **second group** with the same name is inserted. The first group is left with only some of its members, and a schedule may already be using it. The same happens if the user presses Back during the save: `lifecycleScope` is cancelled between inserts. Edit mode has the same problem when deletes succeed and inserts fail. That changes who receives the next send.
**Fix:** add a single DAO transaction and call it once:
```kotlin
@Transaction suspend fun saveGroup(group: ContactGroup, keepIds: Set<Long>, removeIds: List<Long>, add: List<GroupMember>): Long {
    val id = if (group.id == 0L) insertGroup(group) else { updateGroup(group); group.id }
    removeIds.forEach { deleteMember(it) }
    add.forEach { insertMember(it.copy(id = 0, groupId = id)) }
    return id
}
```
After a successful create, store the returned id so a retry updates the group instead of inserting a new one. Run the save in a scope that is not cancelled when the activity finishes, or in `withContext(NonCancellable)`.

## 5. SHOULD-FIX: A schedule can be saved to an empty group, and it will never send
`ui/AddEditScheduleActivity.kt:558-568`; `GroupsActivity.kt:275-303`
**What happens:** the user taps "Create a group", types a name and taps Save with no members. That is allowed, and the new group is auto-selected (finding 6). Saving the schedule then succeeds because `recipientCount = 0` is never checked. At send time `GroupResolver` returns `Empty`, so nothing is sent on the day the user expected a text to go out.
**Fix:** in `saveSchedule()`, after finding `group`: `if (group.memberCount == 0) { toast(R.string.group_has_no_people) /* "This group has no one in it yet. Add people on the Groups screen." */; return }`. Optionally show "No one yet" in the picker row in the error colour.

## 6. SHOULD-FIX: The "Create a group" round trip takes extra taps and can select a group that no longer exists
`ui/AddEditScheduleActivity.kt:84-94`, `:255-257`, `:697-710`; `ui/GroupsActivity.kt:300-303`
**What happens:** tapping "Create a group" opens the Groups *list*, which is empty. The user must then tap the FAB, fill in the sheet, tap Save, and then press Back, because the activity does not finish after creating the group. If they create group A and then delete it before going back, `EXTRA_CREATED_GROUP_ID` still points at A. `loadGroups(forceGroupMode = true)` then switches to group mode, shows "Choose a group", and Save is blocked.
**Fix:** launch with `GroupsActivity.intent(this).putExtra(EXTRA_START_CREATE, true)` and, in `onCreate`, call `showGroupEditorSheet(null)` when `savedInstanceState == null` and the extra is set. After a successful create when launched this way, call `setResult(RESULT_OK, …)` and then `finish()`. In `confirmDeleteGroup`, call `setResult(RESULT_CANCELED)` if the deleted id is the one in the pending result. In `loadGroups`, only force group mode if `groups.any { it.id == selectGroupId }`.

## 7. SHOULD-FIX (accessibility): The Repeat, Notify and Send-if-missed switches have no accessible name
`res/layout/activity_add_edit_schedule.xml:432-443`, `:589-600`, `:610-621`
**What happens:** each label is a separate `TextView` next to an unlabeled `MaterialSwitch`. TalkBack and Switch Access focus the switch and announce only "Off, switch", so a blind user cannot tell which option they are turning on.
**Fix:** put the label on the switch and remove the TextView: `<MaterialSwitch android:layout_width="match_parent" android:text="@string/repeat_label" …/>`. Do the same for the other two. At minimum add `android:labelFor` on each TextView.

## 8. SHOULD-FIX (accessibility): Colour swatches all read "Colour", don't announce which is selected, and are smaller than 48dp
`ui/GroupsActivity.kt:162-183`
**What happens:** a TalkBack user hears "Colour" eight times and cannot tell which colour is selected. Each target is 36×36dp, below the 48dp minimum.
**Fix:** add a `GroupColours.NAMES` string-array (Blue, Green, …). Set `contentDescription = names[i]` and, in `paintSwatches()`, set `v.isSelected = c == selectedColour` and `ViewCompat.setStateDescription(v, if (selected) getString(R.string.selected) else null)`. Make the view 48dp with a 6dp inset (draw a 36dp oval via `InsetDrawable`) or set `minimumWidth/minimumHeight = dp(48)`.

## 9. SHOULD-FIX: The greyed-out group toggle is dimmed twice, and the "Create a group" link is a small target
`ui/AddEditScheduleActivity.kt:658-666`; `res/layout/activity_add_edit_schedule.xml:57-82`
**What happens:** `isEnabled = false` already applies the Material disabled colours (38% text and outline). Setting `alpha = 0.38f` on top of that leaves about 14% opacity, so on light theme and on OLED dark theme "Choose group" is close to invisible. TalkBack says "Choose group, disabled" with no reason given. The link below it uses `minHeight="34dp"`, `textSize="13sp"` and a `-6dp` top margin, so the target is under 48dp and sits on top of the toggle's bottom edge.
**Fix:** remove the `alpha` line and the redundant `isClickable`. Add `ViewCompat.setStateDescription(groupButton, getString(R.string.no_groups_yet))` when there are no groups. Change the link to `android:minHeight="48dp"`, remove `textSize` (use the TextButton default `?attr/textAppearanceLabelLarge`), and remove the negative margin.

## 10. NIT: Opening an existing group, members load asynchronously and can wipe a contact the user just added
`ui/GroupsActivity.kt:222-230`
**What happens:** the user opens an existing group and quickly taps "Add from contacts" (or "Add by number" → Add) before `getMembers` returns. The `addDraftMember` runs first, then `draftMembers.clear(); addAll(loaded)` removes it. The duplicate check is also skipped against members that haven't loaded yet. This is unlikely on fast phones but possible on slow devices.
**Fix:** keep both add buttons disabled until loading finishes, or merge instead of replacing: `val added = draftMembers.filter { it.id == 0L }; draftMembers.clear(); draftMembers.addAll(loaded); added.forEach { addDraftMember(it.name, it.number) }`.

## 11. NIT: The time UI is always 12-hour with hard-coded "AM/PM", and several labels are hard-coded English
`ui/AddEditScheduleActivity.kt:448`, `:463-472`, `:834-858`; `res/layout/activity_add_edit_schedule.xml:470`, `:488`, `:518`, `:641`
**What happens:** a UK/EU user with 24-hour time sees "8:00 PM" and a 12-hour clock picker. That is a wrong-time risk when picking 20:00 vs 08:00. `cutoffLabelToMinutes` compares against literal English strings, so translating `missed_cutoff_options` would silently save the 2-hour default for every choice. `"Interval"`, `"Daily"`, `"Days"` and `"2 hours"` are hard-coded in the XML.
**Fix:** use `TimeFormat` from `if (DateFormat.is24HourFormat(this)) CLOCK_24H else CLOCK_12H` and display the time with `DateFormat.getTimeFormat(this).format(cal.time)`. Map the cutoff by array index against an `IntArray` of minutes, not by label. Move the literals into `strings.xml`.

## 12. NIT (copy and a cleaner Create screen)
- `strings.xml:198` `send_to_group` = "Choose group" sits next to "People", so a verb is paired with a noun. The picker placeholder already says "Choose a group". → change it to **"Group"**.
- `strings.xml:183` "%2$d schedule(s) use this group…": use a `<plurals>`. Also shorten it: "%d schedules use this group. They won't send until you pick another group."
- `strings.xml:13` `please_select_contact` "Please select a contact" also fires when the user typed numbers or is in phone mode. → "Add at least one person".
- `activity_add_edit_schedule.xml:568`: the Options chevron has `contentDescription="@string/options_label"`, so TalkBack reads "Options, Options" and never announces whether the section is expanded or collapsed. → set `contentDescription="@null"` on the icon and call `ViewCompat.setStateDescription(layoutOptionsHeader, expanded ? "Expanded" : "Collapsed")` in `applyOptionsExpanded()`.
- Clutter: the Recipients card stacks two segmented toggles (People/Choose group, then Contact/Phone number) and the "0/160" counter is always on screen. Drop the Contact/Phone toggle: show the "Add contact" button and the number field (with its + end icon) together. Enable the counter only after about 120 characters. It is also misleading, because a `{name}` expansion or a single emoji (the limit drops to 70 characters) splits the message into multiple parts anyway.

---
Checked with no issues found: `GroupResolver` (de-dupes by digits, skips blank numbers, `Deleted`/`Empty` handled), `MergeTags` (escaped ICU regex is correct, the lambda replacement avoids `$` injection from contact names), the FK cascade on member delete, `GroupDao` queries, the edit flow when the group no longer exists (save is blocked with "Please choose a group"), and that the `saveResult` LiveData is cleared so it doesn't fire again.
