package com.elias.autosms.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.elias.autosms.R
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityMainBinding
import com.elias.autosms.repository.SmsScheduleRepository
import com.elias.autosms.ui.adapter.SmsScheduleAdapter
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.ReviewPrompter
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
    private var isReady = false
    private var bannerDismissedUntilLeave = false
    private var pendingEnableScheduleId: Long? = null

    companion object {
        const val EXTRA_OPEN_PERMISSION_GUIDE = "open_permission_guide"
        // Per-process guards so these system prompts don't reappear on every rotation/launch.
        private var exactAlarmPromptShownThisProcess = false
        private var notificationPromptShownThisProcess = false
    }

    // Disclosure screen -> system SEND_SMS dialog. RESULT_OK means granted.
    private val disclosureLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                updateReminderModeBanner()
                if (result.resultCode == RESULT_OK && SmsPermission.isGranted(this)) {
                    Toast.makeText(this, getString(R.string.permissions_granted), Toast.LENGTH_SHORT).show()
                    checkSpecialPermissions()
                } else if (!SmsPermission.isGranted(this) && AppPrefs.wasSmsPermissionDenied(this)) {
                    // User hit a denial / restricted-settings block on first launch: guide them right away.
                    SmsPermissionGuideSheet.show(supportFragmentManager)
                } else {
                    // Reminder mode: the tap-to-send notification needs POST_NOTIFICATIONS on 13+.
                    requestNotificationPermissionIfNeeded()
                }
            }

    private val notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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
        if (savedInstanceState == null && !openedGuideFromIntent) checkPermissions()
        observeSchedules()
        restoreAlarmsIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleGuideIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateReminderModeBanner()
        // "A quick favour" review card after the 3rd successful automated send.
        ReviewPrompter.maybeShow(this)
    }

    override fun onStop() {
        super.onStop()
        // Dismissible only for the current visit: bring the banner back on next return/launch.
        if (!isChangingConfigurations) {
            bannerDismissedUntilLeave = false
        }
    }

    override fun onDestroy() {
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
    private fun setupRecyclerView() {
        adapter =
                SmsScheduleAdapter(
                        onToggleClick = { schedule ->
                            val turningOn = !schedule.isEnabled
                            if (turningOn && !SmsPermission.isGranted(this)) {
                                pendingEnableScheduleId = schedule.id
                                // Revert switch visually until SEND_SMS is granted.
                                adapter.notifyDataSetChanged()
                                bannerDismissedUntilLeave = false
                                updateReminderModeBanner()
                                SmsPermissionGuideSheet.show(supportFragmentManager)
                            } else {
                                viewModel.toggleSchedule(schedule.id, turningOn)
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
        binding.recyclerView.adapter = adapter
        // Do not call setHasFixedSize(true): recyclerView is wrap_content inside a
        // NestedScrollView, so adapter updates must trigger requestLayout() to grow/shrink.
    }

    private fun setupReminderModeBanner() {
        val openGuide = { SmsPermissionGuideSheet.show(supportFragmentManager) }
        binding.btnEnableAutoSend.setOnClickListener { openGuide() }
        binding.cardReminderMode.setOnClickListener { openGuide() }
        binding.btnDismissSmsBanner.setOnClickListener {
            bannerDismissedUntilLeave = true
            updateReminderModeBanner()
        }
    }

    private fun updateReminderModeBanner() {
        val show = !SmsPermission.isGranted(this) && !bannerDismissedUntilLeave
        binding.cardReminderMode.visibility =
                if (show) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun setupPermissionGuideResultListener() {
        supportFragmentManager.setFragmentResultListener(
                SmsPermissionGuideSheet.REQUEST_KEY,
                this
        ) { _, bundle ->
            val granted =
                    bundle.getBoolean(SmsPermissionGuideSheet.RESULT_GRANTED, false) &&
                            SmsPermission.isGranted(this)
            updateReminderModeBanner()
            val pendingId = pendingEnableScheduleId
            pendingEnableScheduleId = null
            if (granted && pendingId != null) {
                viewModel.toggleSchedule(pendingId, true)
            }
            if (granted) {
                checkSpecialPermissions()
            }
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
            binding.emptyView.visibility =
                    if (schedules.isEmpty()) {
                        android.view.View.VISIBLE
                    } else {
                        android.view.View.GONE
                    }
            // signal that data is ready so splash screen can dismiss
            isReady = true
        }
    }

    private fun setupSortButton() {
        binding.btnSort.setOnClickListener {
            val dialog = BottomSheetDialog(this)
            val sheetView = layoutInflater.inflate(R.layout.dialog_sort_options, binding.root, false)
            dialog.setContentView(sheetView)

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
    // Later launches never re-prompt on their own; the reminder-mode banner offers it.
    private fun checkPermissions() {
        if (SmsPermission.isGranted(this)) {
            checkSpecialPermissions()
        } else if (!AppPrefs.isDisclosureSeen(this)) {
            launchDisclosure()
        } else {
            requestNotificationPermissionIfNeeded()
        }
    }

    private fun launchDisclosure() {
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

    private fun checkSpecialPermissions() {
        if (!checkAlarmPermission()) checkBatteryOptimization()
    }

    // Android 12+: "Alarms & reminders" special access for exact send times.
    // Explain first, then open the system screen; once per app process so we don't nag.
    // Returns true if a dialog was shown.
    private fun checkAlarmPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || exactAlarmPromptShownThisProcess) return false
        val alarmManager = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
        if (alarmManager.canScheduleExactAlarms()) return false
        exactAlarmPromptShownThisProcess = true
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.exact_alarm_title)
                .setMessage(R.string.exact_alarm_message)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    try {
                        startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                        .setData(Uri.fromParts("package", packageName, null))
                        )
                    } catch (e: ActivityNotFoundException) {
                        Log.w("MainActivity", "No exact-alarm settings screen", e)
                    }
                }
                .setNegativeButton(R.string.later, null)
                .show()
        return true
    }

    // Optional tip, shown once ever. Uses the battery-optimisation settings LIST
    // (no REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission needed). setAlarmClock()
    // is already Doze-exempt; this only helps on aggressive OEM builds.
    private fun checkBatteryOptimization() {
        if (AppPrefs.isBatteryTipShown(this)) return
        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) return
        AppPrefs.setBatteryTipShown(this)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.battery_optimization)
                .setMessage(R.string.battery_optimization_message)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e: ActivityNotFoundException) {
                        Log.w("MainActivity", "No battery optimisation settings screen", e)
                    }
                }
                .setNegativeButton(R.string.later, null)
                .show()
    }

    // Show confirmation dialog before deleting a schedule
    private fun showDeleteConfirmation(scheduleId: Long, contactName: String) {
        MaterialAlertDialogBuilder(this)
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
