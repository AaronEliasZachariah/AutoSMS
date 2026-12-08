package com.elias.autosms.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.elias.autosms.R
import com.elias.autosms.data.GroupWithCount
import com.elias.autosms.data.MergeTags
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityAddEditScheduleBinding
import com.elias.autosms.viewmodel.AddEditScheduleViewModel
import com.elias.autosms.viewmodel.AddEditScheduleViewModelFactory
import com.elias.autosms.viewmodel.SaveResult
import com.google.android.material.chip.Chip
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.launch

class AddEditScheduleActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAddEditScheduleBinding
    private lateinit var viewModel: AddEditScheduleViewModel

    // contact name and number. null if not selected
    // Everyone this schedule sends to; each gets an individual SMS.
    private val recipients = mutableListOf<Recipient>()

    // "Send to" mode: a saved group (resolved at send time) instead of the people above.
    private var sendToGroup = false
    private var groups: List<GroupWithCount> = emptyList()
    private var selectedGroupId: Long? = null
    private var groupsLoaded = false
    private var firstMemberName: String? = null

    // time selection - default to 9:00 am
    private var selectedHour = 9
    private var selectedMinute = 0

    // create or edit mode?
    private var isEditMode = false

    private var scheduleId: Long = 0
    private var originalCreatedAt: Long = System.currentTimeMillis()
    private var selectedDateMillis: Long = MaterialDatePicker.todayInUtcMilliseconds()

    // handle result from contact picker
    private val contactPickerLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    result.data?.data?.let { uri -> handleContactSelection(uri) }
                }
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAddEditScheduleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Inset the ScrollView with margins, not padding. ScrollView ignores its own padding
        // when it scrolls a focused or requested child into view, so with the bars/keyboard as
        // padding a field could be "scrolled into view" yet sit clipped under the keyboard or
        // nav bar (e.g. the message box, Select time, Save on small screens).
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                            WindowInsetsCompat.Type.displayCutout() or
                            WindowInsetsCompat.Type.ime()
            )
            v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                setMargins(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            }
            insets
        }

        setupViewModel()
        setupViews()
        handleIntent()
    }

    // Groups may have been created/edited on the Groups screen while we were away.
    override fun onResume() {
        super.onResume()
        loadGroups()
    }

    override fun onDestroy() {
        super.onDestroy()
        cleanupResources()
    }

    private fun cleanupResources() {
        recipients.clear()
    }

    private fun setupViewModel() {
        val factory = AddEditScheduleViewModelFactory(application)
        viewModel = ViewModelProvider(this, factory)[AddEditScheduleViewModel::class.java]

        // only show success toast and finish when save actually succeeded; on error we stay here so they can retry.
        viewModel.saveResult.observe(this) { result ->
            result ?: return@observe
            viewModel.clearSaveResult()
            when (result) {
                is SaveResult.Success -> {
                    if (result.isEdit) {
                        Toast.makeText(this, getString(R.string.schedule_updated), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, getString(R.string.schedule_saved), Toast.LENGTH_SHORT).show()
                    }
                    finish()
                }
                is SaveResult.Error -> {
                    Toast.makeText(this, getString(R.string.schedule_save_error), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupViews() {
        val now = Calendar.getInstance()
        selectedHour = now.get(Calendar.HOUR_OF_DAY)
        selectedMinute = now.get(Calendar.MINUTE)

        // Initialize date to today's local date
        val today = Calendar.getInstance()
        today.set(Calendar.HOUR_OF_DAY, 0)
        today.set(Calendar.MINUTE, 0)
        today.set(Calendar.SECOND, 0)
        today.set(Calendar.MILLISECOND, 0)
        selectedDateMillis = today.timeInMillis

        updateTimeDisplay()
        updateDateDisplay()

        // handle contact vs phone number mode toggle
        binding.toggleGroupContactType.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                when (checkedId) {
                    R.id.buttonContactMode -> {
                        binding.layoutContactMode.visibility = View.VISIBLE
                        binding.layoutPhoneMode.visibility = View.GONE
                    }
                    R.id.buttonPhoneMode -> {
                        binding.layoutContactMode.visibility = View.GONE
                        binding.layoutPhoneMode.visibility = View.VISIBLE
                    }
                }
            }
        }

        binding.toggleGroupContactType.check(R.id.buttonContactMode)

        // People vs saved group
        binding.toggleSendTo.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                sendToGroup = checkedId == R.id.buttonSendGroup
                applySendToMode()
            }
        }
        binding.toggleSendTo.check(R.id.buttonSendPeople)
        binding.autoCompleteGroup.setOnItemClickListener { _, _, position, _ ->
            selectedGroupId = groups.getOrNull(position)?.id
            refreshGroupInfo()
        }
        binding.buttonManageGroups.setOnClickListener { startActivity(GroupsActivity.intent(this)) }
        binding.editTextMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = updateMergePreview()
        })
        binding.layoutCustomMessage.visibility = View.VISIBLE

        binding.buttonSelectContact.setOnClickListener { openContactPicker() }
        binding.inputLayoutPhoneNumber.setEndIconOnClickListener { addTypedNumbers(showErrors = true) }
        binding.editTextPhoneNumber.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addTypedNumbers(showErrors = true)
                true
            } else false
        }
        binding.switchNotifyOnSend.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) requestNotificationPermissionIfNeeded()
        }
        renderRecipients()
        binding.buttonSelectTime.setOnClickListener { showTimePicker() }
        binding.buttonSelectDate.setOnClickListener { showDatePicker() }
        binding.buttonSave.setOnClickListener { saveSchedule() }
        binding.buttonCancel.setOnClickListener { finish() }

        // debounced phone number input listener
        binding.editTextPhoneNumber.addTextChangedListener(
                object : TextWatcher {
                    private var lastText = ""

                    override fun beforeTextChanged(
                            s: CharSequence?,
                            start: Int,
                            count: Int,
                            after: Int
                    ) {}
                    override fun onTextChanged(
                            s: CharSequence?,
                            start: Int,
                            before: Int,
                            count: Int
                    ) {}

                    override fun afterTextChanged(s: Editable?) {
                        val phoneNumber = s.toString().trim()

                        if (phoneNumber != lastText) {
                            lastText = phoneNumber

                            if (phoneNumber.isNotEmpty()) {
                                binding.textPhoneNumberDisplay.text =
                                        getString(R.string.phone_display_format, phoneNumber)
                                binding.textPhoneNumberDisplay.visibility = View.VISIBLE
                            } else {
                                binding.textPhoneNumberDisplay.visibility = View.GONE
                            }
                        }
                    }
                }
        )

        // Setup frequency dropdown adapter
        val frequencyOptions = resources.getStringArray(R.array.frequency_options)
        val frequencyAdapter =
                ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, frequencyOptions)
        binding.autoCompleteFrequency.setAdapter(frequencyAdapter)

        // Setup period unit dropdown adapter
        val unitOptions = resources.getStringArray(R.array.period_units_options)
        val unitAdapter =
                ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, unitOptions)
        binding.autoCompletePeriodUnit.setAdapter(unitAdapter)

        // Handle frequency selection changes to show/hide custom period fields
        binding.autoCompleteFrequency.setOnItemClickListener { _, _, position, _ ->
            val selectedFrequency = frequencyOptions[position]
            if (selectedFrequency == SmsSchedule.FREQUENCY_CUSTOM &&
                            binding.switchRecurring.isChecked
            ) {
                binding.layoutCustomPeriod.visibility = View.VISIBLE
            } else {
                binding.layoutCustomPeriod.visibility = View.GONE
            }
            updateRecurrenceWarning()
        }

        binding.autoCompletePeriodUnit.setOnItemClickListener { _, _, _, _ ->
            updateRecurrenceWarning()
        }

        binding.switchRecurring.setOnCheckedChangeListener { _, isChecked ->
            binding.inputLayoutFrequency.isEnabled = isChecked
            binding.inputLayoutCustomPeriod.isEnabled = isChecked
            binding.inputLayoutPeriodUnit.isEnabled = isChecked

            val alpha = if (isChecked) 1.0f else 0.5f
            binding.inputLayoutFrequency.alpha = alpha
            binding.layoutCustomPeriod.alpha = alpha

            // Show/hide custom recurrence fields based on current frequency selection
            if (isChecked &&
                            binding.autoCompleteFrequency.text.toString() ==
                                    SmsSchedule.FREQUENCY_CUSTOM
            ) {
                binding.layoutCustomPeriod.visibility = View.VISIBLE
            } else {
                binding.layoutCustomPeriod.visibility = View.GONE
            }
            updateRecurrenceWarning()
        }

        binding.switchRecurring.isChecked = false
        binding.inputLayoutFrequency.isEnabled = false
        binding.inputLayoutFrequency.alpha = 0.5f

        updateRecurrenceWarning()

        // -- send-if-missed toggle + cutoff dropdown --
        val cutoffOptions = resources.getStringArray(R.array.missed_cutoff_options)
        val cutoffAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, cutoffOptions)
        binding.autoCompleteMissedCutoff.setAdapter(cutoffAdapter)

        binding.switchSendIfMissed.isChecked = true
        binding.inputLayoutMissedCutoff.isEnabled = true
        binding.inputLayoutMissedCutoff.alpha = 1.0f

        binding.switchSendIfMissed.setOnCheckedChangeListener { _, isChecked ->
            binding.inputLayoutMissedCutoff.isEnabled = isChecked
            binding.inputLayoutMissedCutoff.alpha = if (isChecked) 1.0f else 0.5f
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    private fun handleIntent() {
        val schedule = IntentCompat.getParcelableExtra(intent, "schedule", SmsSchedule::class.java)

        if (schedule != null) {
            isEditMode = true
            scheduleId = schedule.id
            originalCreatedAt = schedule.createdAt
            selectedDateMillis = schedule.startDate // Load saved start date
            title = getString(R.string.title_edit_schedule)

            if (recipients.isEmpty()) recipients.addAll(schedule.recipients())
            renderRecipients()
            if (schedule.groupId != null) {
                selectedGroupId = schedule.groupId
                binding.toggleSendTo.check(R.id.buttonSendGroup)
            }
            binding.switchNotifyOnSend.isChecked = schedule.notifyOnSend

            binding.editTextMessage.setText(schedule.message)
            selectedHour = schedule.hour
            selectedMinute = schedule.minute
            updateTimeDisplay()
            updateDateDisplay()

            // --- fill in frequency, unit, and recurring state ---
            binding.switchRecurring.isChecked = schedule.isRecurring

            binding.inputLayoutFrequency.isEnabled = schedule.isRecurring
            binding.inputLayoutFrequency.alpha = if (schedule.isRecurring) 1.0f else 0.5f

            binding.autoCompleteFrequency.setText(schedule.frequency, false)

            if (schedule.frequency == SmsSchedule.FREQUENCY_CUSTOM) {
                if (schedule.isRecurring) binding.layoutCustomPeriod.visibility = View.VISIBLE
                binding.editTextCustomPeriod.setText(schedule.period.toString())
                binding.autoCompletePeriodUnit.setText(schedule.periodUnit, false)
            } else {
                binding.layoutCustomPeriod.visibility = View.GONE
            }
            updateRecurrenceWarning()

            // --- send-if-missed ---
            binding.switchSendIfMissed.isChecked = schedule.sendIfMissed
            binding.inputLayoutMissedCutoff.isEnabled = schedule.sendIfMissed
            binding.inputLayoutMissedCutoff.alpha = if (schedule.sendIfMissed) 1.0f else 0.5f
            binding.autoCompleteMissedCutoff.setText(cutoffMinutesToLabel(schedule.missedCutoffMinutes), false)
        } else {
            title = getString(R.string.title_add_schedule)
        }
    }

    private fun openContactPicker() {
        // ACTION_PICK on Phone.CONTENT_URI: the system contacts app returns one row and
        // grants us temporary read access to it, so no READ_CONTACTS permission is needed.
        val intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        try {
            contactPickerLauncher.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.error_contact_details), Toast.LENGTH_SHORT).show()
        }
    }

    // using query()?.use { } so the cursor is closed once when the block exits; we used to close it again in finally, which could double-close.
    private fun handleContactSelection(uri: Uri) {
        try {
            val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex =
                            cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numberIndex =
                            cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

                    if (nameIndex != -1 && numberIndex != -1) {
                        val contactName = cursor.getString(nameIndex)
                        val phoneNumber = cursor.getString(numberIndex)

                        if (!phoneNumber.isNullOrBlank()) {
                            addRecipient(Recipient(contactName ?: phoneNumber, phoneNumber))
                        }
                    } else {
                        Toast.makeText(
                                        this,
                                        getString(R.string.error_contact_details),
                                        Toast.LENGTH_SHORT
                                )
                                .show()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(
                    this,
                    getString(R.string.error_retrieving_contact, e.message.orEmpty()),
                    Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun showTimePicker() {
        val timePicker =
                MaterialTimePicker.Builder()
                        .setTimeFormat(TimeFormat.CLOCK_12H)
                        .setHour(selectedHour)
                        .setMinute(selectedMinute)
                        .setTitleText(getString(R.string.select_time_title))
                        .build()

        timePicker.addOnPositiveButtonClickListener {
            selectedHour = timePicker.hour
            selectedMinute = timePicker.minute
            updateTimeDisplay()
        }

        timePicker.show(supportFragmentManager, "TIME_PICKER")
    }

    private fun updateTimeDisplay() {
        val hourStr =
                if (selectedHour == 0) "12"
                else if (selectedHour > 12) "${selectedHour - 12}" else "$selectedHour"

        val minuteStr = if (selectedMinute < 10) "0$selectedMinute" else "$selectedMinute"
        val amPm = if (selectedHour < 12) "AM" else "PM"

        binding.textSelectedTime.text = "$hourStr:$minuteStr $amPm"
    }

    private fun showDatePicker() {
        // Convert to UTC for the picker display so it doesn't show "Yesterday"
        val localCalendar = Calendar.getInstance()
        localCalendar.timeInMillis = selectedDateMillis

        // Calculate "Today" in UTC components to match Local Today
        // This ensures that if it's Jan 29 Local, we block Jan 28, even if it's still Jan 28 UTC.
        val todayLocal = Calendar.getInstance()
        val todayUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        todayUtc.clear()
        todayUtc.set(Calendar.YEAR, todayLocal.get(Calendar.YEAR))
        todayUtc.set(Calendar.MONTH, todayLocal.get(Calendar.MONTH))
        todayUtc.set(Calendar.DAY_OF_MONTH, todayLocal.get(Calendar.DAY_OF_MONTH))
        val todayUtcMillis = todayUtc.timeInMillis

        val utcCalendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utcCalendar.clear()
        utcCalendar.set(Calendar.YEAR, localCalendar.get(Calendar.YEAR))
        utcCalendar.set(Calendar.MONTH, localCalendar.get(Calendar.MONTH))
        utcCalendar.set(Calendar.DAY_OF_MONTH, localCalendar.get(Calendar.DAY_OF_MONTH))

        // If currently selected date is in the past (e.g. editing an old schedule),
        // default the picker selection to Today.
        var selection = utcCalendar.timeInMillis
        if (selection < todayUtcMillis) {
            selection = todayUtcMillis
        }

        val constraintsBuilder =
                com.google.android.material.datepicker.CalendarConstraints.Builder()
                        .setValidator(
                                com.google.android.material.datepicker.DateValidatorPointForward
                                        .from(todayUtcMillis)
                        )

        val picker =
                MaterialDatePicker.Builder.datePicker()
                        .setTitleText(getString(R.string.select_start_date))
                        .setSelection(selection)
                        .setCalendarConstraints(constraintsBuilder.build())
                        .build()

        picker.addOnPositiveButtonClickListener { pickedSelection ->
            // MaterialDatePicker returns UTC MS. We need to respect that but display/store
            // meaningfully.
            // However, our App logic relies on Local Calendar for "Days", "Hours".
            // We'll interpret the selection as: "The user picked this calendar day".

            // 1. Convert UTC selection to Calendar components
            val pickedUtcCalendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            pickedUtcCalendar.timeInMillis = pickedSelection

            // 2. Create Local Calendar with those components
            val pickedLocalCalendar = Calendar.getInstance()
            pickedLocalCalendar.set(Calendar.YEAR, pickedUtcCalendar.get(Calendar.YEAR))
            pickedLocalCalendar.set(Calendar.MONTH, pickedUtcCalendar.get(Calendar.MONTH))
            pickedLocalCalendar.set(
                    Calendar.DAY_OF_MONTH,
                    pickedUtcCalendar.get(Calendar.DAY_OF_MONTH)
            )
            pickedLocalCalendar.set(Calendar.HOUR_OF_DAY, 0)
            pickedLocalCalendar.set(Calendar.MINUTE, 0)
            pickedLocalCalendar.set(Calendar.SECOND, 0)
            pickedLocalCalendar.set(Calendar.MILLISECOND, 0)

            selectedDateMillis = pickedLocalCalendar.timeInMillis
            updateDateDisplay()
        }

        picker.show(supportFragmentManager, "DATE_PICKER")
    }

    private fun updateDateDisplay() {
        val format = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())
        binding.textSelectedDate.text = format.format(Date(selectedDateMillis))
    }

    private fun updateRecurrenceWarning() {
        val isRecurring = binding.switchRecurring.isChecked
        val frequency = binding.autoCompleteFrequency.text.toString()
        val unit = binding.autoCompletePeriodUnit.text.toString()

        val isHourly =
                frequency == SmsSchedule.FREQUENCY_HOURLY ||
                        (frequency == SmsSchedule.FREQUENCY_CUSTOM &&
                                unit == SmsSchedule.UNIT_HOURS)

        if (isRecurring && isHourly) {
            binding.textHourlyWarning.visibility = View.VISIBLE
        } else {
            binding.textHourlyWarning.visibility = View.GONE
        }
    }

    private fun saveSchedule() {
        val message = binding.editTextMessage.text.toString().trim()

        val contactName: String
        val phoneNumber: String
        val groupId: Long?
        val recipientCount: Int
        if (sendToGroup) {
            val group = groups.firstOrNull { it.id == selectedGroupId }
            if (group == null) {
                Toast.makeText(this, getString(R.string.group_pick_required), Toast.LENGTH_SHORT).show()
                return
            }
            // Members are looked up at send time; the name is only a snapshot for display.
            contactName = group.name
            phoneNumber = ""
            groupId = group.id
            recipientCount = group.memberCount
        } else {
            // Pick up anything typed but not yet added with the + button.
            if (!addTypedNumbers(showErrors = true)) return
            if (recipients.isEmpty()) {
                Toast.makeText(this, getString(R.string.please_select_contact), Toast.LENGTH_SHORT).show()
                return
            }
            val packed = SmsSchedule.packRecipients(recipients)
            contactName = packed.first
            phoneNumber = packed.second
            groupId = null
            recipientCount = recipients.size
        }

        if (message.isEmpty()) {
            Toast.makeText(this, getString(R.string.please_enter_message), Toast.LENGTH_SHORT).show()
            return
        }

        val isRecurring = binding.switchRecurring.isChecked
        val frequency = binding.autoCompleteFrequency.text.toString()
        val periodUnit = binding.autoCompletePeriodUnit.text.toString()

        var period = 1
        if (frequency == SmsSchedule.FREQUENCY_CUSTOM) {
            val periodStr = binding.editTextCustomPeriod.text.toString()
            if (periodStr.isNotEmpty()) {
                period = periodStr.toIntOrNull() ?: 1
                if (period < 1) period = 1
            }
        }

        val schedule =
                SmsSchedule(
                        id = if (isEditMode) scheduleId else 0,
                        contactName = contactName,
                        phoneNumber = phoneNumber,
                        message = message,
                        hour = selectedHour,
                        minute = selectedMinute,
                        frequency = frequency,
                        period = period,
                        periodUnit = periodUnit,
                        isRecurring = isRecurring,
                        isEnabled = true,
                        startDate = selectedDateMillis,
                        createdAt = originalCreatedAt,
                        sendIfMissed = binding.switchSendIfMissed.isChecked,
                        missedCutoffMinutes = cutoffLabelToMinutes(
                                binding.autoCompleteMissedCutoff.text.toString()
                        ),
                        notifyOnSend = binding.switchNotifyOnSend.isChecked,
                        groupId = groupId
                )

        if (recipientCount > GroupDetailActivity.LARGE_GROUP) {
            // Carrier charges/limits: make the user confirm before we commit to it.
            AlertDialog.Builder(this)
                    .setTitle(getString(R.string.many_recipients_title, recipientCount))
                    .setMessage(R.string.many_recipients_message)
                    .setPositiveButton(R.string.many_recipients_continue) { _, _ -> persist(schedule) }
                    .setNegativeButton(R.string.cancel_button, null)
                    .show()
        } else {
            persist(schedule)
        }
    }

    // don't toast or finish here — wait for saveResult; we only finish when the ViewModel reports success.
    private fun persist(schedule: SmsSchedule) {
        if (isEditMode) {
            viewModel.updateSchedule(schedule)
        } else {
            viewModel.insertSchedule(schedule)
        }
    }

    // ---- send to: people / group ----

    private fun applySendToMode() {
        binding.layoutPeopleSection.visibility = if (sendToGroup) View.GONE else View.VISIBLE
        binding.layoutGroupSection.visibility = if (sendToGroup) View.VISIBLE else View.GONE
        refreshGroupInfo()
        updateMergePreview()
    }

    private fun loadGroups() {
        lifecycleScope.launch {
            val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
            groups = dao.getGroupsWithCount()
            groupsLoaded = true
            binding.autoCompleteGroup.setAdapter(
                    ArrayAdapter(this@AddEditScheduleActivity, android.R.layout.simple_dropdown_item_1line, groups.map { it.name })
            )
            val selected = groups.firstOrNull { it.id == selectedGroupId }
            binding.autoCompleteGroup.setText(selected?.name.orEmpty(), false)
            firstMemberName = selected?.let { dao.getMembers(it.id).firstOrNull { m -> m.number.isNotBlank() }?.displayName }
            lastPreviewGroupId = selected?.id
            refreshGroupInfo()
            updateMergePreview()
        }
    }

    private fun refreshGroupInfo() {
        if (!sendToGroup) return
        val selected = groups.firstOrNull { it.id == selectedGroupId }
        binding.textGroupInfo.text = when {
            !groupsLoaded -> ""
            selected != null -> when (selected.memberCount) {
                0 -> getString(R.string.group_info_empty)
                1 -> getString(R.string.group_info_one)
                else -> getString(R.string.group_info_members, selected.memberCount)
            }
            selectedGroupId != null -> getString(R.string.group_info_missing)
            groups.isEmpty() -> getString(R.string.group_info_no_groups)
            else -> getString(R.string.group_pick_none)
        }
        if (selected != null && selected.id != lastPreviewGroupId) {
            lastPreviewGroupId = selected.id
            lifecycleScope.launch {
                val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
                firstMemberName = dao.getMembers(selected.id).firstOrNull { it.number.isNotBlank() }?.displayName
                updateMergePreview()
            }
        }
        updateMergePreview()
    }

    private var lastPreviewGroupId: Long? = null

    /** Live preview of the {name} merge tag for the first person who will receive it. */
    private fun updateMergePreview() {
        val message = binding.editTextMessage.text?.toString().orEmpty()
        val name: String? = if (sendToGroup) firstMemberName else null
        val show = sendToGroup && MergeTags.hasTags(message) && name != null
        binding.textMergePreview.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            binding.textMergePreview.text = getString(
                    R.string.merge_preview,
                    name!!.ifBlank { getString(R.string.merge_preview_person) },
                    MergeTags.apply(message, name)
            )
        }
    }

    // maps between the dropdown labels and the minutes value we store in the DB
    private fun cutoffLabelToMinutes(label: String): Int {
        return when (label) {
            "5 minutes" -> 5
            "15 minutes" -> 15
            "30 minutes" -> 30
            "1 hour" -> 60
            "2 hours" -> 120
            "6 hours" -> 360
            "No limit" -> SmsSchedule.CUTOFF_NO_LIMIT
            else -> SmsSchedule.DEFAULT_CUTOFF_MINUTES
        }
    }

    private fun cutoffMinutesToLabel(minutes: Int): String {
        return when (minutes) {
            5 -> "5 minutes"
            15 -> "15 minutes"
            30 -> "30 minutes"
            60 -> "1 hour"
            120 -> "2 hours"
            360 -> "6 hours"
            SmsSchedule.CUTOFF_NO_LIMIT -> "No limit"
            else -> "2 hours"
        }
    }

    // ---- recipients ----

    private fun addRecipient(r: Recipient): Boolean {
        val digits = r.number.filter { it.isDigit() }
        if (recipients.any { it.number.filter { c -> c.isDigit() } == digits }) {
            Toast.makeText(this, getString(R.string.recipient_already_added), Toast.LENGTH_SHORT).show()
            return false
        }
        recipients += r
        renderRecipients()
        return true
    }

    /**
     * Adds every number typed in the phone field (comma / semicolon / newline separated).
     * @return false if something typed was invalid (field is left as-is for correction).
     */
    private fun addTypedNumbers(showErrors: Boolean): Boolean {
        val raw = binding.editTextPhoneNumber.text?.toString().orEmpty()
        val numbers = raw.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (numbers.isEmpty()) return true
        val invalid = numbers.firstOrNull { !isValidPhoneNumber(it) }
        if (invalid != null) {
            if (showErrors) {
                Toast.makeText(this, getString(R.string.please_enter_valid_phone_number), Toast.LENGTH_SHORT).show()
            }
            return false
        }
        numbers.forEach { n ->
            val digits = n.filter { it.isDigit() }
            if (recipients.none { it.number.filter { c -> c.isDigit() } == digits }) recipients += Recipient(n, n)
        }
        binding.editTextPhoneNumber.setText("")
        renderRecipients()
        return true
    }

    private fun renderRecipients() {
        val group = binding.chipGroupRecipients
        group.removeAllViews()
        recipients.forEach { r ->
            val chip = Chip(this).apply {
                text = if (r.name == r.number) r.number else "${r.name} (${r.number})"
                isCloseIconVisible = true
                closeIconContentDescription = getString(R.string.remove_recipient, r.name)
                setOnCloseIconClickListener {
                    recipients.remove(r)
                    renderRecipients()
                }
            }
            group.addView(chip)
        }
        updateMergePreview()
        group.visibility = if (recipients.isEmpty()) View.GONE else View.VISIBLE
        binding.textSelectedContact.visibility = if (recipients.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelableArrayList(STATE_RECIPIENTS, ArrayList(recipients))
        outState.putBoolean(STATE_SEND_TO_GROUP, sendToGroup)
        selectedGroupId?.let { outState.putLong(STATE_GROUP_ID, it) }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        val saved = BundleCompat.getParcelableArrayList(savedInstanceState, STATE_RECIPIENTS, Recipient::class.java)
        selectedGroupId = if (savedInstanceState.containsKey(STATE_GROUP_ID)) savedInstanceState.getLong(STATE_GROUP_ID) else null
        if (savedInstanceState.getBoolean(STATE_SEND_TO_GROUP)) binding.toggleSendTo.check(R.id.buttonSendGroup)
        if (saved != null) {
            recipients.clear()
            recipients.addAll(saved)
            renderRecipients()
        }
    }

    private val notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // "Notify me when sent" needs POST_NOTIFICATIONS on Android 13+; ask in context.
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun isValidPhoneNumber(phoneNumber: String): Boolean {
        val digitsOnly = phoneNumber.replace(Regex("[^0-9]"), "")

        // ensure at least 3 digits
        return digitsOnly.length >= 3
    }

    companion object {
        private const val STATE_RECIPIENTS = "recipients"
        private const val STATE_SEND_TO_GROUP = "sendToGroup"
        private const val STATE_GROUP_ID = "groupId"
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
