package com.elias.autosms.ui

import android.Manifest
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import com.elias.autosms.R
import com.elias.autosms.databinding.ItemPermissionStepBinding
import com.elias.autosms.databinding.SheetSmsPermissionGuideBinding
import com.elias.autosms.utils.AppPermission
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.OemGuideStrings
import com.elias.autosms.utils.OemPermissionGuide
import com.elias.autosms.utils.PermissionHealth
import com.elias.autosms.utils.PermissionHealthReport
import com.elias.autosms.utils.SettingsIntents
import com.elias.autosms.utils.SmsPermission
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors

/**
 * Guided Material 3 bottom sheet for enabling SEND_SMS (plus optional reliability permissions).
 * Step 1 tries the standard runtime prompt first; if permanently denied or blocked, Step 2 shows
 * OEM-tailored Settings instructions including Android 13+ "Allow restricted settings" steps.
 * Returning from Settings automatically re-checks and flips to the success state ("Texting is on ✓").
 */
class SmsPermissionGuideSheet : BottomSheetDialogFragment() {

    private var _binding: SheetSmsPermissionGuideBinding? = null
    private val binding get() = _binding!!

    private var showManualSteps = false
    private var softDeniedOnce = false
    private var resultDelivered = false

    private val smsPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val ctx = context ?: return@registerForActivityResult
                AppPrefs.setDisclosureSeen(ctx)
                AppPrefs.setSmsPermissionAsked(ctx)
                if (granted) {
                    AppPrefs.clearSmsPermissionDenied(ctx)
                } else {
                    AppPrefs.setSmsPermissionDenied(ctx)
                    val activity = activity
                    if (activity != null) {
                        val health = PermissionHealth.inspect(activity)
                        if (health.isSmsPermanentlyDenied || health.isRestrictedSettingsLikely) {
                            showManualSteps = true
                        } else {
                            softDeniedOnce = true
                        }
                    } else {
                        softDeniedOnce = true
                    }
                }
                if (_binding != null) renderState()
            }

    private val notificationPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val ctx = context ?: return@registerForActivityResult
                if (granted) {
                    AppPrefs.clearNotificationPermissionDenied(ctx)
                } else {
                    AppPrefs.setNotificationPermissionDenied(ctx)
                }
                if (_binding != null) renderState()
            }

    override fun getTheme(): Int = R.style.ThemeOverlay_AutoSMS_BottomSheetDialog

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            showManualSteps = savedInstanceState.getBoolean(STATE_SHOW_MANUAL_STEPS, false)
            softDeniedOnce = savedInstanceState.getBoolean(STATE_SOFT_DENIED_ONCE, false)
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
            if (!SettingsIntents.openAppDetails(requireContext())) {
                Toast.makeText(
                                requireContext(),
                                R.string.perm_guide_settings_unavailable,
                                Toast.LENGTH_LONG
                        )
                        .show()
            }
        }

        binding.buttonDone.setOnClickListener {
            deliverResult(granted = true)
            dismiss()
        }

        binding.buttonNotNow.setOnClickListener {
            deliverResult(granted = SmsPermission.isGranted(requireContext()))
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
            SettingsIntents.openExactAlarmSettings(requireContext())
        }

        binding.buttonExtraBattery.setOnClickListener {
            SettingsIntents.openBatterySettings(requireContext())
        }

        renderState()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) renderState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHOW_MANUAL_STEPS, showManualSteps)
        outState.putBoolean(STATE_SOFT_DENIED_ONCE, softDeniedOnce)
    }

    override fun onDismiss(dialog: DialogInterface) {
        val granted = context?.let { SmsPermission.isGranted(it) } ?: false
        deliverResult(granted)
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun deliverResult(granted: Boolean) {
        if (resultDelivered || !isAdded) return
        resultDelivered = true
        parentFragmentManager.setFragmentResult(REQUEST_KEY, bundleOf(RESULT_GRANTED to granted))
    }

    private fun renderState() {
        val act = activity ?: return
        val health = PermissionHealth.inspect(act)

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

        val missingOptional = health.missingOptional
        b.cardExtras.visibility = if (missingOptional.isEmpty()) View.GONE else View.VISIBLE
        b.rowExtraNotifications.visibility =
                if (AppPermission.POST_NOTIFICATIONS in missingOptional) View.VISIBLE else View.GONE
        b.rowExtraExactAlarms.visibility =
                if (AppPermission.EXACT_ALARMS in missingOptional) View.VISIBLE else View.GONE
        b.rowExtraBattery.visibility =
                if (AppPermission.BATTERY_UNRESTRICTED in missingOptional) View.VISIBLE else View.GONE

        if (AppPermission.BATTERY_UNRESTRICTED in missingOptional) {
            val oem = OemPermissionGuide.detectOem(Build.MANUFACTURER, Build.BRAND)
            val hint = OemPermissionGuide.batteryHintFor(oem)
            b.textExtraBatteryDesc.setText(OemGuideStrings.batteryHint(hint))
        }
    }

    companion object {
        const val TAG = "SmsPermissionGuideSheet"
        const val REQUEST_KEY = "sms_permission_guide_result"
        const val RESULT_GRANTED = "granted"

        private const val STATE_SHOW_MANUAL_STEPS = "show_manual_steps"
        private const val STATE_SOFT_DENIED_ONCE = "soft_denied_once"

        fun show(fm: FragmentManager) {
            if (fm.isStateSaved) return
            if (fm.findFragmentByTag(TAG) != null) return
            SmsPermissionGuideSheet().show(fm, TAG)
        }
    }
}
