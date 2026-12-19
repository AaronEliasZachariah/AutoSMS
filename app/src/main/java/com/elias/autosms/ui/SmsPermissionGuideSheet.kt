package com.elias.autosms.ui

import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.elias.autosms.R
import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.databinding.ItemPermissionStepBinding
import com.elias.autosms.databinding.SheetSmsPermissionGuideBinding
import com.elias.autosms.receiver.SmsSentCallbackRegistry
import com.elias.autosms.receiver.SmsSentReceiver
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.HibernationStatus
import com.elias.autosms.utils.OemGuideStrings
import com.elias.autosms.utils.OemPermissionGuide
import com.elias.autosms.utils.PermissionHealth
import com.elias.autosms.utils.PermissionHealthReport
import com.elias.autosms.utils.SettingsIntents
import com.elias.autosms.utils.SmsPermission
import com.elias.autosms.utils.TestSmsOutcome
import com.elias.autosms.utils.TestSmsResultMapper
import com.elias.autosms.worker.SmsManagerProvider
import com.elias.autosms.worker.SmsManagerResolution
import com.elias.autosms.worker.SmsRateLimiter
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Guided Material 3 bottom sheet for enabling SEND_SMS and viewing unified Setup health:
 * SMS permission, exact alarms, app hibernation, battery optimization (+ OEM hint),
 * notifications, and an inline "Send a test text" checker.
 */
class SmsPermissionGuideSheet : BottomSheetDialogFragment() {

    private var _binding: SheetSmsPermissionGuideBinding? = null
    private val binding get() = _binding!!

    private var showManualSteps = false
    private var softDeniedOnce = false
    private var resultDelivered = false
    private var hibernationStatus: HibernationStatus = HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
    private var testSmsExpanded = false
    private var activeTestSmsToken: String? = null
    private var testSmsJob: Job? = null

    private val smsPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val ctx = context ?: return@registerForActivityResult
                AppPrefs.setDisclosureSeen(ctx)
                AppPrefs.setSmsPermissionAsked(ctx)
                if (granted) {
                    AppPrefs.clearSmsPermissionDenied(ctx)
                } else {
                    AppPrefs.setSmsPermissionDenied(ctx)
                    val act = activity
                    if (act != null) {
                        val health = PermissionHealth.inspect(act, hibernationStatus)
                        if (health.isSmsPermanentlyDenied || health.isRestrictedSettingsLikely) {
                            showManualSteps = true
                        } else {
                            softDeniedOnce = true
                        }
                    } else {
                        softDeniedOnce = true
                    }
                }
                if (_binding != null && isAdded) renderState()
            }

    private val notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val ctx = context ?: return@registerForActivityResult
                if (granted) {
                    AppPrefs.clearNotificationPermissionDenied(ctx)
                } else {
                    AppPrefs.setNotificationPermissionDenied(ctx)
                }
                if (_binding != null && isAdded) renderState()
            }

    private val hibernationLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                refreshHibernationAndRender()
            }

    override fun getTheme(): Int = R.style.ThemeOverlay_AutoSMS_BottomSheetDialog

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            showManualSteps = savedInstanceState.getBoolean(STATE_SHOW_MANUAL_STEPS, false)
            softDeniedOnce = savedInstanceState.getBoolean(STATE_SOFT_DENIED_ONCE, false)
            testSmsExpanded = savedInstanceState.getBoolean(STATE_TEST_SMS_EXPANDED, false)
        }
    }

    override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View {
        _binding = SheetSmsPermissionGuideBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        dialog?.setOnShowListener { d ->
            val bottomSheet =
                    (d as? BottomSheetDialog)
                            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            bottomSheet?.let { sheet ->
                BottomSheetBehavior.from(sheet).apply {
                    state = BottomSheetBehavior.STATE_EXPANDED
                    skipCollapsed = true
                }
            }
        }

        binding.buttonAllowSms.setOnClickListener {
            smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
        }

        binding.buttonShowManualSteps.setOnClickListener {
            showManualSteps = true
            renderState()
        }

        binding.buttonOpenSettings.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (!SettingsIntents.openAppDetails(ctx)) {
                Toast.makeText(ctx, R.string.perm_guide_settings_unavailable, Toast.LENGTH_LONG).show()
            }
        }

        binding.buttonDone.setOnClickListener {
            deliverResult(granted = true)
            dismiss()
        }

        binding.buttonNotNow.setOnClickListener {
            val ctx = context
            deliverResult(granted = ctx != null && SmsPermission.isGranted(ctx))
            dismiss()
        }

        binding.buttonExtraNotifications.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            val canAskRuntime =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !(AppPrefs.wasNotificationPermissionDenied(act) &&
                                    !ActivityCompat.shouldShowRequestPermissionRationale(
                                            act,
                                            Manifest.permission.POST_NOTIFICATIONS
                                    ))
            if (canAskRuntime) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                SettingsIntents.openNotificationSettings(act)
            }
        }

        binding.buttonExtraExactAlarms.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            SettingsIntents.openExactAlarmSettings(ctx)
        }

        binding.buttonExtraHibernation.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val intent = SettingsIntents.buildManageUnusedAppRestrictionsIntent(ctx)
            if (intent != null) {
                try {
                    hibernationLauncher.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    SettingsIntents.openAppDetails(ctx)
                } catch (_: SecurityException) {
                    SettingsIntents.openAppDetails(ctx)
                }
            } else {
                SettingsIntents.openAppDetails(ctx)
            }
        }

        binding.buttonExtraBattery.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            SettingsIntents.requestIgnoreBatteryOptimizations(ctx)
        }

        binding.buttonExtraDefaultSim.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            SettingsIntents.openSimSettings(ctx)
        }

        binding.switchAllowDefaultSimFallback.setOnCheckedChangeListener { _, isChecked ->
            val ctx = context ?: return@setOnCheckedChangeListener
            if (AppPrefs.isDefaultSimFallbackAllowed(ctx) != isChecked) {
                AppPrefs.setDefaultSimFallbackAllowed(ctx, isChecked)
                if (_binding != null && isAdded) renderState()
            }
        }

        binding.buttonToggleTestSms.setOnClickListener {
            testSmsExpanded = !testSmsExpanded
            binding.layoutTestSmsInput.visibility = if (testSmsExpanded) View.VISIBLE else View.GONE
            if (testSmsExpanded) {
                binding.editTestSmsNumber.requestFocus()
            }
        }
        binding.layoutTestSmsInput.visibility = if (testSmsExpanded) View.VISIBLE else View.GONE

        binding.buttonSendTestSmsNow.setOnClickListener { sendTestSms() }
        binding.editTestSmsNumber.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTestSms()
                true
            } else false
        }

        renderState()
        refreshHibernationAndRender()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && isAdded) {
            renderState()
            refreshHibernationAndRender()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHOW_MANUAL_STEPS, showManualSteps)
        outState.putBoolean(STATE_SOFT_DENIED_ONCE, softDeniedOnce)
        outState.putBoolean(STATE_TEST_SMS_EXPANDED, testSmsExpanded)
    }

    override fun onDismiss(dialog: DialogInterface) {
        val granted = context?.let { SmsPermission.isGranted(it) } ?: false
        deliverResult(granted)
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        testSmsJob?.cancel()
        testSmsJob = null
        activeTestSmsToken?.let {
            SmsSentCallbackRegistry.unregister(it)
            activeTestSmsToken = null
        }
        _binding = null
        super.onDestroyView()
    }

    private fun refreshHibernationAndRender() {
        val ctx = context ?: return
        PermissionHealth.checkHibernationStatus(ctx) { status ->
            hibernationStatus = status
            if (_binding != null && isAdded) renderState()
        }
    }

    private fun deliverResult(granted: Boolean) {
        if (resultDelivered || !isAdded) return
        resultDelivered = true
        parentFragmentManager.setFragmentResult(REQUEST_KEY, bundleOf(RESULT_GRANTED to granted))
    }

    private fun renderState() {
        val act = activity ?: return
        if (!isAdded || _binding == null) return
        val health = PermissionHealth.inspect(act, hibernationStatus)

        if (health.smsGranted) {
            AppPrefs.clearSmsPermissionDenied(act)
            renderSuccess(health)
            return
        }

        if (health.shouldShowSettingsSteps || showManualSteps) {
            renderSettingsSteps(health)
        } else {
            renderRuntimeStep(health)
        }
    }

    private fun renderRuntimeStep(health: PermissionHealthReport) {
        val b = _binding ?: return
        b.layoutStepRuntime.visibility = View.VISIBLE
        b.layoutStepSettings.visibility = View.GONE
        b.layoutStepSuccess.visibility = View.GONE
        b.buttonNotNow.visibility = View.VISIBLE

        val containerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorPrimaryContainer)
        val onContainerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val primaryColor = MaterialColors.getColor(b.root, androidx.appcompat.R.attr.colorPrimary)
        b.cardIconContainer.setCardBackgroundColor(containerColor)
        b.iconHero.setImageResource(R.drawable.ic_notification_send)
        b.iconHero.imageTintList = ColorStateList.valueOf(onContainerColor)
        b.iconBadge.setImageResource(R.drawable.ic_chat_bubble)
        b.iconBadge.imageTintList = ColorStateList.valueOf(primaryColor)

        b.textGuideTitle.setText(R.string.perm_guide_title)
        b.textGuideSubtitle.setText(R.string.perm_guide_subtitle)

        b.textRetryHint.visibility = if (softDeniedOnce) View.VISIBLE else View.GONE
        b.buttonAllowSms.setText(
                if (softDeniedOnce) R.string.perm_guide_try_again else R.string.perm_guide_allow_cta
        )
        b.buttonShowManualSteps.visibility =
                if (softDeniedOnce || health.isRestrictedSettingsLikely) View.VISIBLE else View.GONE
    }

    private fun renderSettingsSteps(health: PermissionHealthReport) {
        val b = _binding ?: return
        b.layoutStepRuntime.visibility = View.GONE
        b.layoutStepSettings.visibility = View.VISIBLE
        b.layoutStepSuccess.visibility = View.GONE
        b.buttonNotNow.visibility = View.VISIBLE

        val containerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorTertiaryContainer)
        val onContainerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorOnTertiaryContainer)
        b.cardIconContainer.setCardBackgroundColor(containerColor)
        b.iconHero.setImageResource(R.drawable.ic_notification_send)
        b.iconHero.imageTintList = ColorStateList.valueOf(onContainerColor)
        b.iconBadge.setImageResource(R.drawable.ic_warning)
        b.iconBadge.imageTintList = ColorStateList.valueOf(onContainerColor)

        b.textGuideTitle.setText(R.string.perm_guide_title)
        b.textGuideSubtitle.setText(R.string.perm_guide_subtitle)

        val plan =
                OemPermissionGuide.buildSmsGuide(
                        manufacturer = Build.MANUFACTURER,
                        brand = Build.BRAND,
                        sdkInt = Build.VERSION.SDK_INT,
                        restrictedSettingsLikely = health.isRestrictedSettingsLikely
                )

        b.textOemHeader.setText(OemGuideStrings.oemHeader(plan.oem))
        b.cardRestrictedExplainer.visibility =
                if (plan.includesRestrictedSettings) View.VISIBLE else View.GONE

        b.layoutStepsContainer.removeAllViews()
        val inflater = LayoutInflater.from(b.root.context)
        plan.steps.forEachIndexed { index, stepKey ->
            val row = ItemPermissionStepBinding.inflate(inflater, b.layoutStepsContainer, false)
            row.textStepNumber.text = (index + 1).toString()
            row.textStepBody.setText(OemGuideStrings.stepText(stepKey))
            b.layoutStepsContainer.addView(row.root)
        }

        if (plan.tips.isEmpty()) {
            b.textTips.visibility = View.GONE
        } else {
            b.textTips.visibility = View.VISIBLE
            b.textTips.text = plan.tips.joinToString("\n") { getString(OemGuideStrings.tipText(it)) }
        }
    }

    private fun renderSuccess(health: PermissionHealthReport) {
        val b = _binding ?: return
        b.layoutStepRuntime.visibility = View.GONE
        b.layoutStepSettings.visibility = View.GONE
        b.layoutStepSuccess.visibility = View.VISIBLE
        b.buttonNotNow.visibility = View.GONE

        val containerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorPrimaryContainer)
        val onContainerColor = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val primaryColor = MaterialColors.getColor(b.root, androidx.appcompat.R.attr.colorPrimary)
        b.cardIconContainer.setCardBackgroundColor(containerColor)
        b.iconHero.setImageResource(R.drawable.ic_check)
        b.iconHero.imageTintList = ColorStateList.valueOf(onContainerColor)
        b.iconBadge.setImageResource(R.drawable.ic_check)
        b.iconBadge.imageTintList = ColorStateList.valueOf(primaryColor)

        b.textGuideTitle.setText(R.string.perm_guide_success_title)
        b.textGuideSubtitle.setText(R.string.perm_guide_success_body)

        // Exact alarms (API 31+)
        b.rowExtraExactAlarms.visibility =
                if (Build.VERSION.SDK_INT >= PermissionHealth.API_EXACT_ALARM) View.VISIBLE else View.GONE
        b.statusExactAlarmsOk.visibility = if (health.exactAlarmsGranted) View.VISIBLE else View.GONE
        b.buttonExtraExactAlarms.visibility = if (health.exactAlarmsGranted) View.GONE else View.VISIBLE

        // Hibernation / unused app restrictions
        val showHibernation = health.hibernationStatus != HibernationStatus.NOT_AVAILABLE_OR_UNKNOWN
        b.rowExtraHibernation.visibility = if (showHibernation) View.VISIBLE else View.GONE
        if (showHibernation) {
            val needsAction = health.hibernationNeedsAction
            b.statusHibernationOk.visibility = if (needsAction) View.GONE else View.VISIBLE
            b.buttonExtraHibernation.visibility = if (needsAction) View.VISIBLE else View.GONE
        }

        // Battery optimization + OEM sleep/autostart hint
        val oem = OemPermissionGuide.detectOem(Build.MANUFACTURER, Build.BRAND)
        val hint = OemPermissionGuide.batteryHintFor(oem)
        b.textExtraBatteryDesc.setText(OemGuideStrings.batteryHint(hint))
        b.statusBatteryOk.visibility = if (health.batteryUnrestricted) View.VISIBLE else View.GONE
        b.buttonExtraBattery.visibility = if (health.batteryUnrestricted) View.GONE else View.VISIBLE

        // Notifications (API 33+)
        b.rowExtraNotifications.visibility =
                if (Build.VERSION.SDK_INT >= PermissionHealth.API_POST_NOTIFICATIONS) View.VISIBLE else View.GONE
        b.statusNotificationsOk.visibility = if (health.notificationsGranted) View.VISIBLE else View.GONE
        b.buttonExtraNotifications.visibility = if (health.notificationsGranted) View.GONE else View.VISIBLE

        // Dual-SIM default SMS SIM (shown only when 2+ SIMs ready and SMS is "Ask every time")
        val dualSimStatus = SmsManagerProvider.getDualSimSmsStatus(b.root.context)
        b.rowExtraDefaultSmsSim.visibility =
                if (dualSimStatus.isAskEveryTimeDualSim) View.VISIBLE else View.GONE
        if (dualSimStatus.isAskEveryTimeDualSim) {
            b.statusDefaultSimOk.visibility = if (dualSimStatus.allowFallback) View.VISIBLE else View.GONE
            if (b.switchAllowDefaultSimFallback.isChecked != dualSimStatus.allowFallback) {
                b.switchAllowDefaultSimFallback.isChecked = dualSimStatus.allowFallback
            }
        }
    }

    private fun sendTestSms() {
        val b = _binding ?: return
        val ctx = context ?: return
        val number = PhoneNumbers.sanitize(b.editTestSmsNumber.text?.toString().orEmpty())
        if (number == null) {
            b.inputLayoutTestSmsNumber.error = getString(R.string.perm_guide_test_sms_invalid_number)
            return
        }
        b.inputLayoutTestSmsNumber.error = null

        if (!SmsPermission.isGranted(ctx)) {
            renderState()
            return
        }

        testSmsJob?.cancel()
        activeTestSmsToken?.let { SmsSentCallbackRegistry.unregister(it) }

        val token = "test_${UUID.randomUUID().toString().take(8)}"
        activeTestSmsToken = token
        val deferred = CompletableDeferred<Int>()
        SmsSentCallbackRegistry.register(token) { _, resultCode ->
            deferred.complete(resultCode)
        }

        val appCtx = ctx.applicationContext
        val intent =
                Intent(appCtx, SmsSentReceiver::class.java).apply {
                    action = "${SmsSentReceiver.ACTION_SMS_SENT}.$token"
                    putExtra(SmsSentReceiver.EXTRA_TOKEN, token)
                    putExtra(SmsSentReceiver.EXTRA_PART, 0)
                }
        val sentIntent =
                PendingIntent.getBroadcast(
                        appCtx,
                        SmsSentCallbackRegistry.nextRequestCode(),
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

        b.buttonSendTestSmsNow.isEnabled = false
        b.textTestSmsStatus.visibility = View.VISIBLE
        b.textTestSmsStatus.setText(R.string.perm_guide_test_sms_sending)

        val resolution = SmsManagerProvider.resolveWithDetails(appCtx)
        val smsManager =
                when (resolution) {
                    is SmsManagerResolution.Ready -> resolution.smsManager
                    SmsManagerResolution.NeedsDefaultSmsSim -> {
                        SmsSentCallbackRegistry.unregister(token)
                        activeTestSmsToken = null
                        b.buttonSendTestSmsNow.isEnabled = true
                        b.textTestSmsStatus.setText(R.string.perm_guide_test_sms_pick_sim)
                        return
                    }
                    SmsManagerResolution.Unavailable -> {
                        SmsSentCallbackRegistry.unregister(token)
                        activeTestSmsToken = null
                        b.buttonSendTestSmsNow.isEnabled = true
                        b.textTestSmsStatus.setText(R.string.perm_guide_test_sms_unavailable)
                        return
                    }
                }

        val testMessage = getString(R.string.perm_guide_test_sms_message)
        val testParts =
                try {
                    smsManager.divideMessage(testMessage).size.coerceAtLeast(1)
                } catch (_: Exception) {
                    1
                }

        testSmsJob =
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        SmsRateLimiter.acquire(appCtx, testParts)
                        try {
                            smsManager.sendTextMessage(
                                    number,
                                    null,
                                    testMessage,
                                    sentIntent,
                                    null
                            )
                        } catch (_: Exception) {
                            _binding?.let { currentBinding ->
                                currentBinding.textTestSmsStatus.setText(R.string.perm_guide_test_sms_failed)
                                currentBinding.buttonSendTestSmsNow.isEnabled = true
                            }
                            return@launch
                        }
                        val code = withTimeoutOrNull(TEST_SMS_TIMEOUT_MS) { deferred.await() }
                        val currentBinding = _binding ?: return@launch
                        val resId =
                                when (TestSmsResultMapper.mapResultCode(code)) {
                                    TestSmsOutcome.SENT -> R.string.perm_guide_test_sms_sent
                                    TestSmsOutcome.NO_SERVICE -> R.string.perm_guide_test_sms_no_service
                                    TestSmsOutcome.RADIO_OFF -> R.string.perm_guide_test_sms_radio_off
                                    TestSmsOutcome.LIMIT_EXCEEDED -> R.string.perm_guide_test_sms_limit
                                    TestSmsOutcome.FAILED -> R.string.perm_guide_test_sms_failed
                                    TestSmsOutcome.TIMED_OUT -> R.string.perm_guide_test_sms_timeout
                                }
                        currentBinding.textTestSmsStatus.setText(resId)
                        currentBinding.buttonSendTestSmsNow.isEnabled = true
                    } finally {
                        SmsSentCallbackRegistry.unregister(token)
                        if (activeTestSmsToken == token) activeTestSmsToken = null
                    }
                }
    }

    companion object {
        const val TAG = "SmsPermissionGuideSheet"
        const val REQUEST_KEY = "sms_permission_guide_result"
        const val RESULT_GRANTED = "granted"

        private const val TEST_SMS_TIMEOUT_MS = 15_000L
        private const val STATE_SHOW_MANUAL_STEPS = "show_manual_steps"
        private const val STATE_SOFT_DENIED_ONCE = "soft_denied_once"
        private const val STATE_TEST_SMS_EXPANDED = "test_sms_expanded"

        fun show(fm: FragmentManager) {
            if (fm.isStateSaved) return
            if (fm.findFragmentByTag(TAG) != null) return
            SmsPermissionGuideSheet().show(fm, TAG)
        }
    }
}
