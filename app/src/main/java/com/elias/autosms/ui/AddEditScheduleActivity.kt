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
import com.elias.autosms.data.GroupColours
import com.elias.autosms.data.GroupWithCount
import com.elias.autosms.data.MergeTags
import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityAddEditScheduleBinding
import com.elias.autosms.databinding.ItemGroupBinding
import com.elias.autosms.databinding.SheetGroupPickerBinding
import com.elias.autosms.utils.AppPrefs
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
    private val deviceCountryIso by lazy { PhoneNumbers.deviceCountryIso(this) }

    // "Send to" mode: a saved group (resolved at send time) instead of the people above.
    private var sendToGroup = false
    private var groups: List<GroupWithCount> = emptyList()
    private var selectedGroupId: Long? = null
    private var groupsLoaded = false
    private var firstMemberName: String? = null

    // Active group picker bottom sheet.
    private var activePickerSheet: BottomSheetDialog? = null
    private var wantGroupMode = false

    private val groupsLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    val createdId = result.data?.getLongExtra(GroupsActivity.EXTRA_CREATED_GROUP_ID, -1L) ?: -1L
                    if (createdId > 0L) {
                        loadGroups(selectGroupId = createdId, forceGroupMode = true)
                        return@registerForActivityResult
                    }
                }
                loadGroups()
            }

    // time selection - default to 9:00 am
    private var selectedHour = 9
    private var selectedMinute = 0

    // create or edit mode?
    private var wasEnabled = true
    private var confirmation: androidx.appcompat.app.AlertDialog? = null
    private var isEditMode = false

    private var scheduleId: Long = 0
    private var originalCreatedAt: Long = System.currentTimeMillis()
    private var selectedDateMillis: Long = MaterialDatePicker.todayInUtcMilliseconds()
    private var optionsExpanded = false
    private val saveDisclosure =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                val schedule = pendingSchedule ?: return@registerForActivityResult
                pendingSchedule = null
                // Not now explicitly selects reminder mode.
                confirmAndPersist(schedule, pendingRecipientCount)
            }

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
        setSupportActionBar(binding.toolbar)
        binding.buttonSelectDate.stackRowIfNeeded()
        binding.buttonSave.stackRowIfNeeded()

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
        // Framework state restoration filters the backing adapter even for read-only dropdowns.
        listOf(binding.autoCompleteFrequency to R.array.frequency_options,
                binding.autoCompletePeriodUnit to R.array.period_units_options,
                binding.autoCompleteMissedCutoff to R.array.missed_cutoff_options).forEach { (view, items) ->
            view.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line,
                    resources.getStringArray(items)))
        }
        loadGroups()
    }

    override fun onDestroy() {
        super.onDestroy()
        cleanupResources()
    }

    private fun cleanupResources() {
        recipients.clear()
        confirmation?.dismiss()
        activePickerSheet?.dismiss()
        activePickerSheet = null
    }

    private fun setupViewModel() {
        val factory = AddEditScheduleViewModelFactory(application)
        viewModel = ViewModelProvider(this, factory)[AddEditScheduleViewModel::class.java]

        // only show success toast and finish when save actually succeeded; on error we stay here so they can retry.
        viewModel.saving.observe(this) { binding.buttonSave.isEnabled = !it }
        viewModel.saveResult.observe(this) { result ->
            result ?: return@observe
            viewModel.clearSaveResult()
            when (result) {
                is SaveResult.Success -> {
                    if (result.isEdit) {
                        Toast.makeText(this, getString(R.string.schedule_updated), Toast.LENGTH_SHORT).show()
                    } else {
                        AppPrefs.markFirstScheduleCreated(this)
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

        // People vs saved group (groups are managed on the dedicated Groups screen).
        binding.toggleSendTo.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.buttonSendGroup && (!groupsLoaded || groups.isEmpty())) {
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
        binding.buttonCreateGroupLink.setOnClickListener {
            groupsLauncher.launch(GroupsActivity.intent(this).putExtra(GroupsActivity.EXTRA_START_CREATE, true))
        }
        binding.editTextMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateMergePreview()
                val count = android.telephony.SmsMessage.calculateLength(s?.toString().orEmpty(), false)[0]
                binding.messageInput.helperText = if (count > 1)
                    resources.getQuantityString(R.plurals.text_count, count, count) else null
            }
        })
        binding.layoutCustomMessage.visibility = View.VISIBLE

        binding.inputLayoutPhoneNumber.setStartIconOnClickListener { openContactPicker() }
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
            binding.layoutCustomPeriod.visibility =
                    if (selectedFrequency == SmsSchedule.FREQUENCY_CUSTOM && binding.switchRecurring.isChecked) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
        }

        binding.switchRecurring.setOnCheckedChangeListener { _, isChecked ->
            binding.layoutRepeatDetails.visibility = if (isChecked) View.VISIBLE else View.GONE
            binding.layoutCustomPeriod.visibility =
                    if (isChecked && binding.autoCompleteFrequency.text.toString() == SmsSchedule.FREQUENCY_CUSTOM) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
        }

        binding.switchRecurring.isChecked = false
        binding.layoutRepeatDetails.visibility = View.GONE

        // -- Options (collapsed by default) --
        binding.layoutOptionsHeader.setOnClickListener {
            optionsExpanded = !optionsExpanded
            applyOptionsExpanded()
        }
        applyOptionsExpanded()

        // -- send-if-missed toggle + cutoff dropdown --
        val cutoffOptions = resources.getStringArray(R.array.missed_cutoff_options)
        val cutoffAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, cutoffOptions)
        binding.autoCompleteMissedCutoff.setAdapter(cutoffAdapter)

        binding.switchSendIfMissed.isChecked = true
        binding.inputLayoutMissedCutoff.visibility = View.VISIBLE

        binding.switchSendIfMissed.setOnCheckedChangeListener { _, isChecked ->
            binding.inputLayoutMissedCutoff.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    private fun applyOptionsExpanded() {
        binding.layoutOptionsContent.visibility = if (optionsExpanded) View.VISIBLE else View.GONE
        binding.iconOptionsExpand.rotation = if (optionsExpanded) 180f else 0f
    }

    private fun handleIntent() {
        val schedule = IntentCompat.getParcelableExtra(intent, "schedule", SmsSchedule::class.java)

        if (schedule != null) {
            isEditMode = true
            scheduleId = schedule.id
            originalCreatedAt = schedule.createdAt
            wasEnabled = schedule.isEnabled
            selectedDateMillis = schedule.localStartDate()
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
            binding.autoCompleteFrequency.setText(schedule.frequency, false)
            binding.switchRecurring.isChecked = schedule.isRecurring
            binding.layoutRepeatDetails.visibility = if (schedule.isRecurring) View.VISIBLE else View.GONE

            if (schedule.frequency == SmsSchedule.FREQUENCY_CUSTOM) {
                if (schedule.isRecurring) binding.layoutCustomPeriod.visibility = View.VISIBLE
                binding.editTextCustomPeriod.setText(schedule.period.toString())
                binding.autoCompletePeriodUnit.setText(schedule.periodUnit, false)
            } else {
                binding.layoutCustomPeriod.visibility = View.GONE
            }

            // --- send-if-missed ---
            binding.switchSendIfMissed.isChecked = schedule.sendIfMissed
            binding.inputLayoutMissedCutoff.visibility = if (schedule.sendIfMissed) View.VISIBLE else View.GONE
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
                        val rawNumber = cursor.getString(numberIndex)
                        val cleanNumber = rawNumber?.let { PhoneNumbers.sanitize(it) }

                        if (cleanNumber != null) {
                            val displayName = contactName?.trim().orEmpty().ifBlank { cleanNumber }
                            addRecipient(Recipient(displayName, cleanNumber))
                        } else {
                            Toast.makeText(
                                            this,
                                            getString(R.string.please_enter_valid_phone_number),
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                    } else {
                        Toast.makeText(
                                        this,
                                        getString(R.string.error_contact_details),
                                        Toast.LENGTH_SHORT
                                )
                                .show()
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
                        .setTimeFormat(if (android.text.format.DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
                        .setHour(selectedHour)
                        .setMinute(selectedMinute)
                        .setTitleText(getString(R.string.select_time_title))
                        .build()

        attach(timePicker)
        timePicker.show(supportFragmentManager, "TIME_PICKER")
    }

    private fun attach(timePicker: MaterialTimePicker) {
        timePicker.addOnPositiveButtonClickListener {
            selectedHour = timePicker.hour
            selectedMinute = timePicker.minute
            updateTimeDisplay()
        }

    }

    private fun updateTimeDisplay() {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, selectedHour)
            set(Calendar.MINUTE, selectedMinute)
        }
        binding.textSelectedTime.text = android.text.format.DateFormat.getTimeFormat(this).format(cal.time)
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

        attach(picker)
        picker.show(supportFragmentManager, "DATE_PICKER")
    }

    private fun attach(picker: MaterialDatePicker<Long>) {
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

    }

    private fun updateDateDisplay() {
        val format = android.text.format.DateFormat.getMediumDateFormat(this)
        binding.textSelectedDate.text = format.format(Date(selectedDateMillis))
    }

    private fun saveSchedule() {
        // A second tap may land before the permission activity or confirmation is visible.
        if (pendingSchedule != null || confirmation?.isShowing == true || viewModel.saving.value == true) return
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
            if (group.memberCount == 0) {
                Toast.makeText(this, R.string.group_has_no_people, Toast.LENGTH_LONG).show()
                return
            }
            // Members are looked up at send time; the name is only a snapshot for display.
            contactName = group.name
            phoneNumber = ""
            groupId = group.id
            recipientCount = group.memberCount
        } else {
            // Pick up anything typed in Phone mode but not yet added with the + button.
            if (!binding.editTextPhoneNumber.text.isNullOrBlank() &&
                    !addTypedNumbers(showErrors = true)
            ) return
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
                        isEnabled = wasEnabled,
                        startDate = selectedDateMillis,
                        createdAt = originalCreatedAt,
                        sendIfMissed = binding.switchSendIfMissed.isChecked,
                        missedCutoffMinutes = cutoffLabelToMinutes(
                                binding.autoCompleteMissedCutoff.text.toString()
                        ),
                        notifyOnSend = binding.switchNotifyOnSend.isChecked,
                        groupId = groupId
                )

        if (wasEnabled && !SmsPermission.isGranted(this)) {
            pendingSchedule = schedule
            pendingRecipientCount = recipientCount
            if (!com.elias.autosms.utils.AppPrefs.hasCreatedFirstSchedule(this)) {
                saveDisclosure.launch(Intent(this, PermissionDisclosureActivity::class.java))
            } else {
                SmsPermissionGuideSheet.show(supportFragmentManager)
            }
            return
        }
        confirmAndPersist(schedule, recipientCount)
    }

    private fun confirmAndPersist(schedule: SmsSchedule, recipientCount: Int) {
        if (recipientCount > GroupColours.LARGE_GROUP_THRESHOLD) {
            // Carrier charges/limits: make the user confirm before we commit to it.
            confirmation = MaterialAlertDialogBuilder(this)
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
        viewModel.save(schedule, isEditMode)
    }

    // ---- send to: people / group (picker only; manage groups on GroupsActivity) ----

    private fun updateGroupToggleAvailability() {
        val hasGroups = groups.isNotEmpty()
        val groupButton = binding.buttonSendGroup
        groupButton.isEnabled = hasGroups
        ViewCompat.setStateDescription(groupButton,
                if (hasGroups) null else getString(R.string.groups_empty_title))

        // Show only a small "Create a group" text link when no groups exist.
        binding.buttonCreateGroupLink.visibility = if (groupsLoaded && !hasGroups) View.VISIBLE else View.GONE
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
            if (groups.any { it.id == selectGroupId }) selectedGroupId = selectGroupId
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

            if ((forceGroupMode || wantGroupMode) && groups.any { it.id == selectedGroupId }) {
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
        else -> resources.getQuantityString(R.plurals.group_member_count, count, count)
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
        } else {
            binding.viewSelectedGroupColour.visibility = View.GONE
            binding.textSelectedGroupName.text = getString(R.string.group_pick_none)
            binding.textSelectedGroupCount.visibility = View.GONE
        }

        if (!sendToGroup) return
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
        if (groups.isEmpty()) return
        activePickerSheet?.dismiss()
        val sheet = BottomSheetDialog(this, R.style.ThemeOverlay_AutoSMS_BottomSheetDialog)
        activePickerSheet = sheet
        val sheetBinding = SheetGroupPickerBinding.inflate(layoutInflater)
        sheet.setContentView(sheetBinding.root)
        sheetBinding.root.applySheetInsets()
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
                }
        )
        sheetBinding.recyclerPickerGroups.layoutManager = LinearLayoutManager(this)
        sheetBinding.recyclerPickerGroups.adapter = adapter
        adapter.submitList(groups)

        sheet.setOnDismissListener {
            if (activePickerSheet === sheet) activePickerSheet = null
        }
        sheet.show()
    }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class GroupPickerAdapter(
            private val selectedId: Long?,
            private val memberCountFormatter: (Int) -> String,
            private val onSelect: (GroupWithCount) -> Unit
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
            // Picker sheet is selection-only; edit/delete lives on GroupsActivity.
            holder.binding.buttonRename.visibility = View.GONE
            holder.binding.buttonDelete.visibility = View.GONE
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
    private val cutoffValues = listOf(5, 15, 30, 60, 120, 360, SmsSchedule.CUTOFF_NO_LIMIT)

    private fun cutoffLabelToMinutes(label: String): Int =
            cutoffValues.getOrNull(resources.getStringArray(R.array.missed_cutoff_options).indexOf(label))
                    ?: SmsSchedule.DEFAULT_CUTOFF_MINUTES

    private fun cutoffMinutesToLabel(minutes: Int): String =
            resources.getStringArray(R.array.missed_cutoff_options)[cutoffValues.indexOf(minutes)
                    .takeIf { it >= 0 } ?: cutoffValues.indexOf(SmsSchedule.DEFAULT_CUTOFF_MINUTES)]

    // ---- recipients ----

    private fun addRecipient(r: Recipient): Boolean {
        val cleanNumber = PhoneNumbers.sanitize(r.number)
        if (cleanNumber == null) {
            Toast.makeText(this, getString(R.string.please_enter_valid_phone_number), Toast.LENGTH_SHORT).show()
            return false
        }
        val key = PhoneNumbers.dedupeKey(cleanNumber, deviceCountryIso)
        if (recipients.any { PhoneNumbers.dedupeKey(it.number, deviceCountryIso) == key }) {
            Toast.makeText(this, getString(R.string.recipient_already_added), Toast.LENGTH_SHORT).show()
            return false
        }
        val displayName = r.name.trim().ifBlank { cleanNumber }
        recipients += Recipient(displayName, cleanNumber)
        renderRecipients()
        return true
    }

    /**
     * Adds every number typed in the phone field (comma, semicolon, or newline separated).
     * Rejects explicit DTMF pause/wait sequences and short split fragments so pasted pause
     * extensions never turn into bogus short-code recipients.
     * @return false if something typed was invalid (field is left as-is for correction).
     */
    private fun addTypedNumbers(showErrors: Boolean): Boolean {
        val raw = binding.editTextPhoneNumber.text?.toString().orEmpty()
        val parsed = PhoneNumbers.parseTypedNumbers(raw)
        if (parsed == null) {
            if (showErrors) {
                Toast.makeText(this, getString(R.string.please_enter_valid_phone_number), Toast.LENGTH_SHORT).show()
            }
            return false
        }
        if (parsed.isEmpty()) return true
        parsed.forEach { number ->
            val key = PhoneNumbers.dedupeKey(number, deviceCountryIso)
            if (recipients.none { PhoneNumbers.dedupeKey(it.number, deviceCountryIso) == key }) {
                recipients += Recipient(number, number)
            }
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
                textDirection = View.TEXT_DIRECTION_LTR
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
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("message", binding.editTextMessage.text.toString())
        outState.putInt("hour", selectedHour)
        outState.putInt("minute", selectedMinute)
        outState.putLong("date", selectedDateMillis)
        outState.putParcelable("pendingSchedule", pendingSchedule)
        outState.putInt("pendingCount", pendingRecipientCount)
        outState.putParcelableArrayList(STATE_RECIPIENTS, ArrayList(recipients))
        outState.putBoolean(STATE_SEND_TO_GROUP, sendToGroup)
        outState.putBoolean(STATE_OPTIONS_EXPANDED, optionsExpanded)
        selectedGroupId?.let { outState.putLong(STATE_GROUP_ID, it) }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        savedInstanceState.getString("message")?.let { if (it != binding.editTextMessage.text.toString()) binding.editTextMessage.setText(it) }
        selectedHour = savedInstanceState.getInt("hour", selectedHour)
        selectedMinute = savedInstanceState.getInt("minute", selectedMinute)
        selectedDateMillis = savedInstanceState.getLong("date", selectedDateMillis)
        updateTimeDisplay()
        updateDateDisplay()
        (supportFragmentManager.findFragmentByTag("TIME_PICKER") as? MaterialTimePicker)?.let { attach(it) }
        @Suppress("UNCHECKED_CAST")
        (supportFragmentManager.findFragmentByTag("DATE_PICKER") as? MaterialDatePicker<Long>)?.let { attach(it) }
        pendingSchedule = BundleCompat.getParcelable(savedInstanceState, "pendingSchedule", SmsSchedule::class.java)
        pendingRecipientCount = savedInstanceState.getInt("pendingCount")
        val saved = BundleCompat.getParcelableArrayList(savedInstanceState, STATE_RECIPIENTS, Recipient::class.java)
        selectedGroupId = if (savedInstanceState.containsKey(STATE_GROUP_ID)) savedInstanceState.getLong(STATE_GROUP_ID) else null
        optionsExpanded = savedInstanceState.getBoolean(STATE_OPTIONS_EXPANDED, false)
        applyOptionsExpanded()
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
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (!granted) {
                    binding.switchNotifyOnSend.isChecked = false
                    Toast.makeText(this, R.string.notification_needed, Toast.LENGTH_LONG).show()
                }
            }

    // "Notify me when sent" needs POST_NOTIFICATIONS on Android 13+; ask in context.
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun isValidPhoneNumber(phoneNumber: String): Boolean =
            PhoneNumbers.isValid(phoneNumber)

    companion object {
        private const val STATE_RECIPIENTS = "recipients"
        private const val STATE_SEND_TO_GROUP = "sendToGroup"
        private const val STATE_GROUP_ID = "groupId"
        private const val STATE_OPTIONS_EXPANDED = "optionsExpanded"
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
