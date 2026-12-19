package com.elias.autosms.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.elias.autosms.R
import com.elias.autosms.data.Recipient
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityMainBinding
import com.elias.autosms.repository.SmsScheduleRepository
import com.elias.autosms.ui.adapter.SmsScheduleAdapter
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.CriticalBannerState
import com.elias.autosms.utils.OemGuideStrings
import com.elias.autosms.utils.OemPermissionGuide
import com.elias.autosms.utils.PermissionHealth
import com.elias.autosms.utils.ReviewPrompter
import com.elias.autosms.utils.SmsScheduleManager
import com.elias.autosms.utils.SettingsIntents
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.viewmodel.MainViewModel
import com.elias.autosms.viewmodel.MainViewModelFactory
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var viewModel: MainViewModel
    private lateinit var adapter: SmsScheduleAdapter

    private var bannerDismissedUntilLeave = false
    private var openDialog: android.app.Dialog? = null
    private var disclosureOpen = false

    companion object {
        const val EXTRA_OPEN_PERMISSION_GUIDE = "open_permission_guide"
        const val EXTRA_OPEN_REMINDER_LIST = "open_reminder_list"
        const val EXTRA_REMINDER_TITLE = "reminder_title"
        const val EXTRA_REMINDER_MESSAGE = "reminder_message"
        const val EXTRA_REMINDER_IS_GROUP = "reminder_is_group"
        const val EXTRA_REMINDER_RECIPIENTS = "reminder_recipients"
        // Per-process guard so the notification prompt doesn't reappear on every rotation/launch.
        private var notificationPromptShownThisProcess = false
    }

    // Disclosure screen -> system SEND_SMS dialog. RESULT_OK means granted.
    private val disclosureLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                disclosureOpen = false
            updateReminderModeBanner()
                if (result.resultCode == RESULT_OK && SmsPermission.isGranted(this)) {
                    Toast.makeText(this, getString(R.string.permissions_granted), Toast.LENGTH_SHORT).show()
                    requestNotificationPermissionIfNeeded()
                } else if (!SmsPermission.isGranted(this) && AppPrefs.denialCount(this) > 0) {
                    // User hit a denial / restricted-settings block on first launch: guide them right away.
                    SmsPermissionGuideSheet.show(supportFragmentManager)
                } else {
                    // Reminder mode: the tap-to-send notification needs POST_NOTIFICATIONS on 13+.
                    requestNotificationPermissionIfNeeded()
                }
            }

    private val notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { updateReminderModeBanner() }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        // Android 15+ enforces edge-to-edge for targetSdk 35+; opt in explicitly on all
        // versions and pad for system bars below.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Add smooth exit animation
        splashScreen.setOnExitAnimationListener { splashScreenView ->
            splashScreenView
                    .view
                    .animate()
                    .alpha(0f)
                    .setDuration(300)
                    .setListener(
                            object : android.animation.AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: android.animation.Animator) {
                                    splashScreenView.remove()
                                }
                            }
                    )
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        setupToolbar()
        setupViewModel()
        setupRecyclerView()
        setupFab()
        setupReminderModeBanner()
        setupSortButton()
        setupPermissionGuideResultListener()
        val openedGuideFromIntent = handleGuideIntent(intent)
        val openedReminderFromIntent = handleReminderIntent(intent)
        if (savedInstanceState == null && !openedGuideFromIntent && !openedReminderFromIntent) {
            checkPermissions()
        }
        observeSchedules()
        restoreAlarmsIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleGuideIntent(intent)
        handleReminderIntent(intent)
    }

    // The time-zone broadcast can arrive before BootReceiver has stored the new
    // alarm. Refresh again after the actual alarm changes, coalescing a batch.
    private val refreshCards = Runnable { viewModel.updateSortedList() }
    private val alarmChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("alarm_") || key.startsWith("confirmed_")) {
            binding.root.removeCallbacks(refreshCards)
            binding.root.postDelayed(refreshCards, 100L)
        }
    }
    private val clockFormatChanged = object : android.database.ContentObserver(
            android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = viewModel.updateSortedList()
    }

    private val clockChanged = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            viewModel.updateSortedList()
        }
    }

    override fun onStart() {
        super.onStart()
        getSharedPreferences(SmsScheduleManager.ALARM_PREFS, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(alarmChanged)
        contentResolver.registerContentObserver(
                android.provider.Settings.System.getUriFor(android.provider.Settings.System.TIME_12_24),
                false, clockFormatChanged)
        ContextCompat.registerReceiver(this, clockChanged, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onResume() {
        super.onResume()
        viewModel.updateSortedList()
        updateReminderModeBanner()
        if (disclosureOpen || supportFragmentManager.findFragmentByTag(SmsPermissionGuideSheet.TAG) != null) return
        // One-time explained battery-exemption prompt only after the first schedule is created.
        if (!maybeShowPostFirstScheduleBatteryPrompt()) {
            // "A quick favour" review card after the 3rd successful automated send.
            ReviewPrompter.maybeShow(this)
        }
    }

    override fun onStop() {
        getSharedPreferences(SmsScheduleManager.ALARM_PREFS, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(alarmChanged)
        binding.root.removeCallbacks(refreshCards)
        contentResolver.unregisterContentObserver(clockFormatChanged)
        unregisterReceiver(clockChanged)
        super.onStop()
        // Dismissible only for the current visit: bring the banner back on next return/launch.
        if (!isChangingConfigurations) {
            bannerDismissedUntilLeave = false
        }
    }

    override fun onDestroy() {
        openDialog?.dismiss()
        super.onDestroy()
        // Clean up resources to prevent memory leaks
        cleanupResources()
    }

    private fun cleanupResources() {
        // Clear adapter to prevent memory leaks
        binding.recyclerView.adapter = null
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean =
            when (item.itemId) {
                R.id.action_groups -> {
                    startActivity(GroupsActivity.intent(this))
                    true
                }
                R.id.action_setup_health -> {
                    SmsPermissionGuideSheet.show(supportFragmentManager)
                    true
                }
                R.id.action_rate -> {
                    ReviewPrompter.showManual(this)
                    true
                }
                R.id.action_feedback -> {
                    ReviewPrompter.sendFeedback(this)
                    true
                }
                else -> super.onOptionsItemSelected(item)
            }

    // Setup toolbar with menu
    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.app_name)
    }

    // Initialize ViewModel with factory
    private fun setupViewModel() {
        val factory = MainViewModelFactory(application)
        viewModel = ViewModelProvider(this, factory)[MainViewModel::class.java]
    }

    // Setup RecyclerView with adapter for displaying schedules
    private val header by lazy {
        com.elias.autosms.databinding.ItemScheduleHeaderBinding.inflate(layoutInflater, binding.recyclerView, false)
    }

    private fun setupRecyclerView() {
        adapter =
                SmsScheduleAdapter(
                        onToggleClick = { schedule, turningOn ->
                            viewModel.toggleSchedule(schedule.id, turningOn)
                            if (turningOn && !SmsPermission.isGranted(this)) {
                                bannerDismissedUntilLeave = false
                                updateReminderModeBanner()
                                requestNotificationPermissionIfNeeded()
                            }
                        },
                        onEditClick = { schedule ->
                            val intent = Intent(this, AddEditScheduleActivity::class.java)
                            intent.putExtra("schedule", schedule)
                            startActivity(intent)
                        },
                        onDeleteClick = { schedule ->
                            showDeleteConfirmation(schedule.id, schedule.recipientSummary())
                        }
                )

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        val top = object : androidx.recyclerview.widget.RecyclerView.Adapter<HeaderHolder>() {
            override fun getItemCount() = 1
            override fun onCreateViewHolder(parent: android.view.ViewGroup, type: Int) = HeaderHolder(header.root)
            override fun onBindViewHolder(holder: HeaderHolder, position: Int) = Unit
        }
        binding.recyclerView.adapter = androidx.recyclerview.widget.ConcatAdapter(top, adapter)
    }

    private class HeaderHolder(view: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view)

    private fun setupReminderModeBanner() {
        val openGuide = { SmsPermissionGuideSheet.show(supportFragmentManager) }
        header.btnEnableAutoSend.setOnClickListener { openGuide() }
        header.cardReminderMode.setOnClickListener { openGuide() }
        header.btnDismissSmsBanner.setOnClickListener {
            bannerDismissedUntilLeave = true
            updateReminderModeBanner()
        }
    }

    private fun updateReminderModeBanner() {
        if (bannerDismissedUntilLeave) {
            header.cardReminderMode.visibility = android.view.View.GONE
            return
        }
        when (PermissionHealth.inspect(this).criticalBanner) {
            CriticalBannerState.SMS_OFF -> {
                header.textBannerTitle.setText(R.string.sms_off_banner_title)
                header.textBannerBody.setText(if (com.elias.autosms.utils.SmsFallbackNotifier.canPostNotifications(this))
                    R.string.sms_off_banner_body else R.string.reminders_blocked)
                header.cardReminderMode.visibility = android.view.View.VISIBLE
            }
            CriticalBannerState.EXACT_ALARMS_OFF -> {
                header.textBannerTitle.setText(R.string.exact_alarms_banner_title)
                header.textBannerBody.setText(R.string.exact_alarms_banner_body)
                header.cardReminderMode.visibility = android.view.View.VISIBLE
            }
            CriticalBannerState.NONE -> {
                header.cardReminderMode.visibility = android.view.View.GONE
            }
        }
    }

    private fun setupPermissionGuideResultListener() {
        supportFragmentManager.setFragmentResultListener(
                SmsPermissionGuideSheet.REQUEST_KEY,
                this
        ) { _, _ ->
            updateReminderModeBanner()
            requestNotificationPermissionIfNeeded()
        }
    }

    private fun handleGuideIntent(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PERMISSION_GUIDE, false) != true) return false
        intent.removeExtra(EXTRA_OPEN_PERMISSION_GUIDE)
        bannerDismissedUntilLeave = false
        updateReminderModeBanner()
        SmsPermissionGuideSheet.show(supportFragmentManager)
        return true
    }

    private fun handleReminderIntent(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(EXTRA_OPEN_REMINDER_LIST, false) != true) return false
        intent.removeExtra(EXTRA_OPEN_REMINDER_LIST)
        val title = intent.getStringExtra(EXTRA_REMINDER_TITLE).orEmpty()
        val message = intent.getStringExtra(EXTRA_REMINDER_MESSAGE).orEmpty()
        val isGroup = intent.getBooleanExtra(EXTRA_REMINDER_IS_GROUP, false)
        val recipients =
                IntentCompat.getParcelableArrayListExtra(
                        intent,
                        EXTRA_REMINDER_RECIPIENTS,
                        Recipient::class.java
                )
                        ?: return false
        ReminderRecipientsSheet.show(supportFragmentManager, title, message, isGroup, recipients)
        return true
    }

    // Schedules can always be created: without SEND_SMS they run in reminder
    // (tap-to-send) mode instead of sending automatically.
    private fun setupFab() {
        binding.fabAdd.setOnClickListener {
            startActivity(Intent(this, AddEditScheduleActivity::class.java))
        }
    }

    // Observe LiveData for schedule updates with lifecycle awareness
    private fun observeSchedules() {
        // Group names/colours/counts for the chips on group schedules (live, so renames show).
        SmsScheduleDatabase.getDatabase(this).groupDao().observeGroupsWithCount()
                .observe(this) { adapter.setGroups(it) }
        viewModel.allSchedules.observe(this) { schedules ->
            adapter.submitList(schedules)
            header.emptyView.visibility =
                    if (schedules.isEmpty()) {
                        android.view.View.VISIBLE
                    } else {
                        android.view.View.GONE
                    }
        }
    }

    private fun setupSortButton() {
        binding.btnSort.setOnClickListener {
            val dialog = BottomSheetDialog(this).also { openDialog = it }
            val sheetView = layoutInflater.inflate(R.layout.dialog_sort_options, binding.root, false)
            dialog.setContentView(sheetView)
            sheetView.applySheetInsets()

            val toggleOrder = sheetView.findViewById<MaterialButtonToggleGroup>(R.id.toggleOrder)
            val radioGroup = sheetView.findViewById<RadioGroup>(R.id.radioGroupCriteria)

            // Set initial state
            val currentDir = viewModel.getSortDirection()
            toggleOrder.check(
                    if (currentDir == MainViewModel.SortDirection.ASC) R.id.btnAsc else R.id.btnDesc
            )

            val currentField = viewModel.getSortField()
            val radioId =
                    when (currentField) {
                        MainViewModel.SortField.NEXT -> R.id.radioNext
                        MainViewModel.SortField.CREATED -> R.id.radioCreated
                        MainViewModel.SortField.TIME -> R.id.radioTime
                        MainViewModel.SortField.START_DATE -> R.id.radioDate
                        MainViewModel.SortField.ENABLED -> R.id.radioEnabled
                    }
            radioGroup.check(radioId)

            // Listeners
            toggleOrder.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (isChecked) {
                    val newDir =
                            if (checkedId == R.id.btnAsc) MainViewModel.SortDirection.ASC
                            else MainViewModel.SortDirection.DESC
                    viewModel.setSortOption(viewModel.getSortField(), newDir)
                }
            }

            radioGroup.setOnCheckedChangeListener { _, checkedId ->
                val newField =
                        when (checkedId) {
                            R.id.radioNext -> MainViewModel.SortField.NEXT
                            R.id.radioCreated -> MainViewModel.SortField.CREATED
                            R.id.radioTime -> MainViewModel.SortField.TIME
                            R.id.radioDate -> MainViewModel.SortField.START_DATE
                            R.id.radioEnabled -> MainViewModel.SortField.ENABLED
                            else -> MainViewModel.SortField.CREATED
                        }
                viewModel.setSortOption(newField, viewModel.getSortDirection())
            }

            dialog.show()
        }
    }

    // Re-sets alarms for all enabled schedules. Covers the case where alarms were
    // silently lost (e.g. user force-stopped the app or exact-alarm permission was revoked).
    // Idempotent: if alarms are already set, this just overwrites them with the same values.
    private fun restoreAlarmsIfNeeded() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                SmsScheduleRepository(applicationContext).rescheduleAllEnabled()
            } catch (e: Exception) {
                Log.e("MainActivity", "Failed to restore alarms", e)
            }
        }
    }

    // First launch: show the prominent disclosure before any SEND_SMS dialog.
    // Later launches never re-prompt on their own; the critical banner / Setup health offers it.
    private fun checkPermissions() {
        if (SmsPermission.isGranted(this)) {
            requestNotificationPermissionIfNeeded()
        } else if (!AppPrefs.isDisclosureSeen(this)) {
            launchDisclosure()
        } else {
            requestNotificationPermissionIfNeeded()
        }
    }

    private fun launchDisclosure() {
        disclosureOpen = true
        disclosureLauncher.launch(Intent(this, PermissionDisclosureActivity::class.java))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED &&
                !notificationPromptShownThisProcess
        ) {
            notificationPromptShownThisProcess = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // One-time explained battery-exemption prompt (Play policy: task automation),
    // shown ONLY after the user has created their first schedule, never on cold start.
    private fun maybeShowPostFirstScheduleBatteryPrompt(): Boolean {
        if (!AppPrefs.hasCreatedFirstSchedule(this)) return false
        if (AppPrefs.isBatteryTipShown(this)) return false
        if (PermissionHealth.isIgnoringBatteryOptimizations(this)) return false
        AppPrefs.setBatteryTipShown(this)
        val oem = OemPermissionGuide.detectOem(Build.MANUFACTURER, Build.BRAND)
        val hint = getString(OemGuideStrings.batteryHint(OemPermissionGuide.batteryHintFor(oem)))
        openDialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.perm_guide_battery_prompt_title)
                .setMessage(getString(R.string.perm_guide_battery_prompt_body, hint))
                .setPositiveButton(R.string.perm_guide_extra_action_allow) { _, _ ->
                    SettingsIntents.requestIgnoreBatteryOptimizations(this)
                }
                .setNegativeButton(R.string.later, null)
                .show()
        return true
    }

    // Show confirmation dialog before deleting a schedule
    private fun showDeleteConfirmation(scheduleId: Long, contactName: String) {
        openDialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_schedule)
                .setMessage(getString(R.string.delete_schedule_confirm, contactName))
                .setPositiveButton(R.string.delete_button) { _, _ ->
                    viewModel.deleteSchedule(scheduleId)
                    Toast.makeText(this, getString(R.string.schedule_deleted), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.cancel_button, null)
                .show()
    }
}
