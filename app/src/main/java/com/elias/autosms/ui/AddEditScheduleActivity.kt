package com.elias.autosms.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.elias.autosms.R
import com.elias.autosms.data.ContactGroup
import com.elias.autosms.data.GroupColours
import com.elias.autosms.data.GroupMember
import com.elias.autosms.data.GroupWithCount
import com.elias.autosms.data.MergeTags
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityAddEditScheduleBinding
import com.elias.autosms.databinding.ItemGroupBinding
import com.elias.autosms.databinding.ItemGroupMemberBinding
import com.elias.autosms.databinding.SheetGroupEditorBinding
import com.elias.autosms.databinding.SheetGroupPickerBinding
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.viewmodel.AddEditScheduleViewModel
import com.elias.autosms.viewmodel.AddEditScheduleViewModelFactory
import com.elias.autosms.viewmodel.SaveResult
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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

    // Active bottom sheets and optional contact-picker callback for the inline group editor.
    private var activePickerSheet: BottomSheetDialog? = null
    private var activeEditorSheet: BottomSheetDialog? = null
    private var pendingSheetContactHandler: ((name: String, number: String) -> Unit)? = null
    private var wantGroupMode = false

    // time selection - default to 9:00 am
    private var selectedHour = 9
    private var selectedMinute = 0

    // create or edit mode?
    private var isEditMode = false

    private var scheduleId: Long = 0
    private var originalCreatedAt: Long = System.currentTimeMillis()
    private var selectedDateMillis: Long = MaterialDatePicker.todayInUtcMilliseconds()
    private var pendingSchedule: SmsSchedule? = null
    private var pendingRecipientCount: Int = 0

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
        setupPermissionGuideResultListener()
        handleIntent()
    }

    private fun setupPermissionGuideResultListener() {
        supportFragmentManager.setFragmentResultListener(
                SmsPermissionGuideSheet.REQUEST_KEY,
                this
        ) { _, bundle ->
            val granted =
                    bundle.getBoolean(SmsPermissionGuideSheet.RESULT_GRANTED, false) &&
                            SmsPermission.isGranted(this)
            val schedule = pendingSchedule
            val count = pendingRecipientCount
            pendingSchedule = null
            pendingRecipientCount = 0
            if (granted && schedule != null) {
                confirmAndPersist(schedule, count)
            }
        }
    }

    // Refresh groups in case anything changed while away.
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
        pendingSheetContactHandler = null
        activePickerSheet?.dismiss()
        activePickerSheet = null
        activeEditorSheet?.dismiss()
        activeEditorSheet = null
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

        // People vs saved group (inline picker/editor — no separate Groups page).
        binding.toggleSendTo.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.buttonSendGroup && groupsLoaded && groups.isEmpty()) {
                    binding.toggleSendTo.check(R.id.buttonSendPeople)
                    return@addOnButtonCheckedListener
                }
                sendToGroup = checkedId == R.id.buttonSendGroup
                if (sendToGroup) wantGroupMode = true else if (groupsLoaded) wantGroupMode = false
                applySendToMode()
            }
        }
        binding.toggleSendTo.check(R.id.buttonSendPeople)
        updateGroupToggleAvailability()
        binding.cardSelectedGroup.setOnClickListener { showGroupPickerSheet() }
        binding.buttonCreateFirstGroup.setOnClickListener { showGroupEditorSheet(null) }
        binding.buttonCreateGroup.setOnClickListener { showGroupEditorSheet(null) }
        binding.buttonEditGroup.setOnClickListener {
            val selected = groups.firstOrNull { it.id == selectedGroupId }
            if (selected != null) showGroupEditorSheet(selected.toGroup())
        }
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
                wantGroupMode = true
                if (!groupsLoaded || groups.isNotEmpty()) {
                    binding.toggleSendTo.check(R.id.buttonSendGroup)
                }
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
        } catch (e: ActivityNotFoundException) {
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
                            val sheetHandler = pendingSheetContactHandler
                            if (sheetHandler != null) {
                                sheetHandler(contactName.orEmpty(), phoneNumber)
                            } else {
                                addRecipient(Recipient(contactName ?: phoneNumber, phoneNumber))
                            }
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

        if (!SmsPermission.isGranted(this)) {
            pendingSchedule = schedule
            pendingRecipientCount = recipientCount
            SmsPermissionGuideSheet.show(supportFragmentManager)
            return
        }
        confirmAndPersist(schedule, recipientCount)
    }

    private fun confirmAndPersist(schedule: SmsSchedule, recipientCount: Int) {
        if (recipientCount > GroupColours.LARGE_GROUP_THRESHOLD) {
            // Carrier charges/limits: make the user confirm before we commit to it.
            MaterialAlertDialogBuilder(this)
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

    // ---- send to: people / group (inline picker & editor) ----

    private fun updateGroupToggleAvailability() {
        val hasGroups = groups.isNotEmpty()
        val groupButton = binding.buttonSendGroup
        groupButton.isEnabled = hasGroups
        groupButton.isClickable = hasGroups
        groupButton.alpha = if (hasGroups) 1.0f else 0.38f

        // Show the clear, separate "Create group" CTA whenever there are no saved groups.
        binding.layoutNoGroupsCta.visibility = if (groupsLoaded && !hasGroups) View.VISIBLE else View.GONE
    }

    private fun applySendToMode() {
        val showGroup = sendToGroup && groups.isNotEmpty()
        binding.layoutPeopleSection.visibility = if (showGroup) View.GONE else View.VISIBLE
        binding.layoutGroupSection.visibility = if (showGroup) View.VISIBLE else View.GONE
        refreshGroupInfo()
        updateMergePreview()
    }

    private fun loadGroups(selectGroupId: Long? = null, forceGroupMode: Boolean = false) {
        lifecycleScope.launch {
            val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
            groups = dao.getGroupsWithCount()
            groupsLoaded = true
            if (selectGroupId != null) selectedGroupId = selectGroupId
            updateGroupToggleAvailability()

            if (groups.isEmpty()) {
                selectedGroupId = null
                firstMemberName = null
                lastPreviewGroupId = null
                if (sendToGroup || binding.toggleSendTo.checkedButtonId == R.id.buttonSendGroup) {
                    sendToGroup = false
                    binding.toggleSendTo.check(R.id.buttonSendPeople)
                }
                applySendToMode()
                return@launch
            }

            if (forceGroupMode || wantGroupMode) {
                sendToGroup = true
                wantGroupMode = true
                if (binding.toggleSendTo.checkedButtonId != R.id.buttonSendGroup) {
                    binding.toggleSendTo.check(R.id.buttonSendGroup)
                }
            }

            val selected = groups.firstOrNull { it.id == selectedGroupId }
            firstMemberName = selected?.let {
                dao.getMembers(it.id).firstOrNull { m -> m.number.isNotBlank() }?.displayName
            }
            lastPreviewGroupId = selected?.id
            applySendToMode()
        }
    }

    private fun memberCountText(count: Int): String = when (count) {
        0 -> getString(R.string.group_member_count_none)
        1 -> getString(R.string.group_member_count_one)
        else -> getString(R.string.group_member_count, count)
    }

    private fun refreshGroupInfo() {
        val selected = groups.firstOrNull { it.id == selectedGroupId }
        if (selected != null) {
            binding.viewSelectedGroupColour.visibility = View.VISIBLE
            binding.viewSelectedGroupColour.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(selected.colour)
            }
            binding.textSelectedGroupName.text = selected.name
            binding.textSelectedGroupCount.visibility = View.VISIBLE
            binding.textSelectedGroupCount.text = memberCountText(selected.memberCount)
            binding.buttonEditGroup.isEnabled = true
            binding.buttonEditGroup.alpha = 1.0f
        } else {
            binding.viewSelectedGroupColour.visibility = View.GONE
            binding.textSelectedGroupName.text = getString(R.string.group_pick_none)
            binding.textSelectedGroupCount.visibility = View.GONE
            binding.buttonEditGroup.isEnabled = false
            binding.buttonEditGroup.alpha = 0.4f
        }

        binding.textGroupSpacingNote.visibility =
                if (sendToGroup && selected != null && selected.memberCount >= 2) View.VISIBLE else View.GONE
        if (!sendToGroup) return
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

    private fun showGroupPickerSheet() {
        if (groups.isEmpty()) {
            showGroupEditorSheet(null)
            return
        }
        activePickerSheet?.dismiss()
        val sheet = BottomSheetDialog(this, R.style.ThemeOverlay_AutoSMS_BottomSheetDialog)
        activePickerSheet = sheet
        val sheetBinding = SheetGroupPickerBinding.inflate(layoutInflater)
        sheet.setContentView(sheetBinding.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        val adapter = GroupPickerAdapter(
                selectedId = selectedGroupId,
                memberCountFormatter = ::memberCountText,
                onSelect = { group ->
                    selectedGroupId = group.id
                    wantGroupMode = true
                    sendToGroup = true
                    sheet.dismiss()
                    refreshGroupInfo()
                },
                onEdit = { group ->
                    sheet.dismiss()
                    showGroupEditorSheet(group.toGroup())
                },
                onDelete = { group ->
                    confirmDeleteGroup(group) {
                        sheet.dismiss()
                    }
                }
        )
        sheetBinding.recyclerPickerGroups.layoutManager = LinearLayoutManager(this)
        sheetBinding.recyclerPickerGroups.adapter = adapter
        adapter.submitList(groups)

        sheetBinding.buttonPickerCreateGroup.setOnClickListener {
            sheet.dismiss()
            showGroupEditorSheet(null)
        }
        sheet.setOnDismissListener {
            if (activePickerSheet === sheet) activePickerSheet = null
        }
        sheet.show()
    }

    /** Create ([existing] == null) or edit a group and its members inline in a modal bottom sheet. */
    private fun showGroupEditorSheet(existing: ContactGroup?) {
        activeEditorSheet?.dismiss()
        val sheet = BottomSheetDialog(this, R.style.ThemeOverlay_AutoSMS_BottomSheetDialog)
        activeEditorSheet = sheet
        val d = SheetGroupEditorBinding.inflate(layoutInflater)
        sheet.setContentView(d.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        d.textSheetTitle.setText(
                if (existing == null) R.string.group_editor_create_title
                else R.string.group_editor_edit_title
        )
        existing?.let { d.editSheetGroupName.setText(it.name) }

        var selectedColour = existing?.colour ?: GroupColours.PRESETS[0]
        val swatches = mutableListOf<View>()
        fun paintSwatches() {
            swatches.forEachIndexed { i, v ->
                val c = GroupColours.PRESETS[i]
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    if (c == selectedColour) setStroke(dp(3), getColor(R.color.swatch_selected_ring))
                }
            }
        }
        GroupColours.PRESETS.forEach { c ->
            val swatch = View(this).apply {
                layoutParams = ViewGroup.MarginLayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) }
                contentDescription = getString(R.string.group_colour_label)
                setOnClickListener {
                    selectedColour = c
                    paintSwatches()
                }
            }
            swatches += swatch
            d.layoutSheetColours.addView(swatch)
        }
        paintSwatches()

        val draftMembers = mutableListOf<GroupMember>()
        val originalMemberIds = mutableSetOf<Long>()

        fun renderMembers() {
            d.layoutSheetMembers.removeAllViews()
            d.textSheetMemberCount.text = memberCountText(draftMembers.size)
            d.textSheetMembersEmpty.visibility = if (draftMembers.isEmpty()) View.VISIBLE else View.GONE
            val warn = draftMembers.size > GroupColours.LARGE_GROUP_THRESHOLD
            d.textSheetLargeWarning.visibility = if (warn) View.VISIBLE else View.GONE
            d.textSheetLargeWarning.text = getString(R.string.group_large_warning, GroupColours.LARGE_GROUP_THRESHOLD)

            draftMembers.forEach { m ->
                val row = ItemGroupMemberBinding.inflate(layoutInflater, d.layoutSheetMembers, false)
                row.textMemberName.text = m.displayName
                row.textMemberNumber.text = m.number
                row.textMemberNumber.visibility = if (m.name.isBlank()) View.GONE else View.VISIBLE
                row.buttonRemove.setOnClickListener {
                    draftMembers.remove(m)
                    renderMembers()
                }
                d.layoutSheetMembers.addView(row.root)
            }
        }

        fun addDraftMember(name: String, number: String): Boolean {
            val trimmed = number.trim()
            val digits = trimmed.filter { it.isDigit() }
            if (draftMembers.any { it.number.filter { c -> c.isDigit() } == digits }) {
                Toast.makeText(this, R.string.recipient_already_added, Toast.LENGTH_SHORT).show()
                return false
            }
            draftMembers += GroupMember(id = 0L, groupId = existing?.id ?: 0L, name = name.trim(), number = trimmed)
            renderMembers()
            return true
        }

        if (existing != null) {
            lifecycleScope.launch {
                val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
                val loaded = dao.getMembers(existing.id)
                originalMemberIds += loaded.map { it.id }
                draftMembers.clear()
                draftMembers.addAll(loaded)
                renderMembers()
            }
        } else {
            renderMembers()
        }

        pendingSheetContactHandler = { name, number -> addDraftMember(name, number) }

        d.buttonSheetAddContact.setOnClickListener { openContactPicker() }
        d.buttonSheetAddNumber.setOnClickListener {
            d.layoutInlineAddNumber.visibility = View.VISIBLE
            d.inputLayoutInlineMemberNumber.error = null
            d.editInlineMemberNumber.requestFocus()
        }
        d.buttonInlineCancel.setOnClickListener {
            d.editInlineMemberName.setText("")
            d.editInlineMemberNumber.setText("")
            d.inputLayoutInlineMemberNumber.error = null
            d.layoutInlineAddNumber.visibility = View.GONE
        }
        d.buttonInlineAdd.setOnClickListener {
            val num = d.editInlineMemberNumber.text?.toString().orEmpty().trim()
            if (!isValidPhoneNumber(num)) {
                d.inputLayoutInlineMemberNumber.error = getString(R.string.please_enter_valid_phone_number)
                return@setOnClickListener
            }
            if (addDraftMember(d.editInlineMemberName.text?.toString().orEmpty(), num)) {
                d.editInlineMemberName.setText("")
                d.editInlineMemberNumber.setText("")
                d.inputLayoutInlineMemberNumber.error = null
                d.layoutInlineAddNumber.visibility = View.GONE
            } else {
                d.inputLayoutInlineMemberNumber.error = getString(R.string.recipient_already_added)
            }
        }

        if (existing != null) {
            d.buttonSheetDelete.visibility = View.VISIBLE
            d.buttonSheetDelete.setOnClickListener {
                val match = groups.firstOrNull { it.id == existing.id }
                        ?: GroupWithCount(existing.id, existing.name, existing.colour, existing.createdAt, draftMembers.size)
                confirmDeleteGroup(match) { sheet.dismiss() }
            }
        }

        d.buttonSheetCancel.setOnClickListener { sheet.dismiss() }
        d.buttonSheetSave.setOnClickListener {
            val name = d.editSheetGroupName.text?.toString().orEmpty().trim()
            if (name.isEmpty()) {
                d.inputLayoutSheetGroupName.error = getString(R.string.group_name_required)
                return@setOnClickListener
            }
            d.inputLayoutSheetGroupName.error = null
            d.buttonSheetSave.isEnabled = false
            lifecycleScope.launch {
                try {
                    val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
                    val groupId = if (existing == null) {
                        val newId = dao.insertGroup(ContactGroup(name = name, colour = selectedColour))
                        draftMembers.forEach { m ->
                            dao.insertMember(GroupMember(groupId = newId, name = m.name, number = m.number))
                        }
                        newId
                    } else {
                        dao.updateGroup(existing.copy(name = name, colour = selectedColour))
                        val keptIds = draftMembers.filter { it.id != 0L }.map { it.id }.toSet()
                        originalMemberIds.filter { it !in keptIds }.forEach { dao.deleteMember(it) }
                        draftMembers.filter { it.id == 0L }.forEach { m ->
                            dao.insertMember(GroupMember(groupId = existing.id, name = m.name, number = m.number))
                        }
                        existing.id
                    }
                    sheet.dismiss()
                    loadGroups(selectGroupId = groupId, forceGroupMode = true)
                } catch (e: Exception) {
                    d.buttonSheetSave.isEnabled = true
                    Toast.makeText(this@AddEditScheduleActivity, R.string.group_error, Toast.LENGTH_LONG).show()
                }
            }
        }

        sheet.setOnDismissListener {
            if (activeEditorSheet === sheet) {
                activeEditorSheet = null
                pendingSheetContactHandler = null
            }
        }
        sheet.show()
    }

    private fun confirmDeleteGroup(group: GroupWithCount, onDeleted: () -> Unit = {}) {
        lifecycleScope.launch {
            val dao = SmsScheduleDatabase.getDatabase(this@AddEditScheduleActivity).groupDao()
            val using = dao.countSchedulesUsing(group.id)
            val message = if (using > 0) getString(R.string.group_delete_confirm_schedules, group.name, using)
                          else getString(R.string.group_delete_confirm, group.name)
            MaterialAlertDialogBuilder(this@AddEditScheduleActivity)
                    .setTitle(R.string.group_delete_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.delete_button) { _, _ ->
                        lifecycleScope.launch {
                            dao.deleteGroup(group.id)
                            Toast.makeText(this@AddEditScheduleActivity, R.string.group_deleted, Toast.LENGTH_SHORT).show()
                            if (selectedGroupId == group.id) selectedGroupId = null
                            onDeleted()
                            loadGroups()
                        }
                    }
                    .setNegativeButton(R.string.cancel_button, null)
                    .show()
        }
    }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class GroupPickerAdapter(
            private val selectedId: Long?,
            private val memberCountFormatter: (Int) -> String,
            private val onSelect: (GroupWithCount) -> Unit,
            private val onEdit: (GroupWithCount) -> Unit,
            private val onDelete: (GroupWithCount) -> Unit
    ) : ListAdapter<GroupWithCount, GroupPickerAdapter.VH>(object : DiffUtil.ItemCallback<GroupWithCount>() {
        override fun areItemsTheSame(a: GroupWithCount, b: GroupWithCount) = a.id == b.id
        override fun areContentsTheSame(a: GroupWithCount, b: GroupWithCount) = a == b
    }) {
        class VH(val binding: ItemGroupBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                VH(ItemGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val g = getItem(position)
            val isSelected = g.id == selectedId
            holder.binding.textGroupName.text = g.name
            holder.binding.textGroupCount.text = memberCountFormatter(g.memberCount)
            holder.binding.viewColour.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(g.colour)
            }
            val strokeAttr = if (isSelected) androidx.appcompat.R.attr.colorPrimary
                             else com.google.android.material.R.attr.colorOutlineVariant
            holder.binding.cardGroupItem.strokeColor = MaterialColors.getColor(holder.binding.cardGroupItem, strokeAttr)
            holder.binding.cardGroupItem.strokeWidth =
                    ((if (isSelected) 2 else 1) * holder.binding.root.resources.displayMetrics.density).toInt()
            holder.binding.cardGroupItem.setOnClickListener { onSelect(g) }
            holder.binding.buttonRename.setOnClickListener { onEdit(g) }
            holder.binding.buttonDelete.setOnClickListener { onDelete(g) }
        }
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
        val bg = MaterialColors.getColor(group, com.google.android.material.R.attr.colorSecondaryContainer)
        val fg = MaterialColors.getColor(group, com.google.android.material.R.attr.colorOnSecondaryContainer)
        recipients.forEach { r ->
            val chip = Chip(this).apply {
                text = if (r.name == r.number) r.number else "${r.name} (${r.number})"
                isCloseIconVisible = true
                closeIconContentDescription = getString(R.string.remove_recipient, r.name)
                chipCornerRadius = dp(16).toFloat()
                chipBackgroundColor = ColorStateList.valueOf(bg)
                setTextColor(fg)
                closeIconTint = ColorStateList.valueOf(fg)
                chipStrokeWidth = 0f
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
        binding.textMultiRecipientSpacingNote.visibility = if (recipients.size >= 2) View.VISIBLE else View.GONE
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
        if (savedInstanceState.getBoolean(STATE_SEND_TO_GROUP)) {
            wantGroupMode = true
            if (!groupsLoaded || groups.isNotEmpty()) binding.toggleSendTo.check(R.id.buttonSendGroup)
        }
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
