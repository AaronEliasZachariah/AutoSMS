package com.elias.autosms.ui

import android.Manifest
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.elias.autosms.R
import com.elias.autosms.databinding.ActivityPermissionDisclosureBinding
import com.elias.autosms.utils.AppPrefs
import com.elias.autosms.utils.SettingsIntents
import com.elias.autosms.utils.SmsPermission

/**
 * Prominent disclosure (Google Play User Data policy) shown BEFORE the SEND_SMS
 * runtime dialog. Continue -> system dialog. Not now -> reminder (tap-to-send) mode.
 * Returns RESULT_OK only if SEND_SMS ends up granted.
 */
class PermissionDisclosureActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPermissionDisclosureBinding

    private val requestSms =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                AppPrefs.setSmsPermissionAsked(this)
                if (granted) {
                    AppPrefs.clearSmsPermissionDenied(this)
                } else {
                    AppPrefs.setSmsPermissionDenied(this)
                }
                finishWith(granted)
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityPermissionDisclosureBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        AppPrefs.setDisclosureSeen(this)

        binding.btnContinue.setOnClickListener { onContinue() }
        binding.btnNotNow.setOnClickListener { finishWith(false) }

        // Predictive back: treat back the same as "Not now".
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finishWith(false)
        })
    }

    override fun onResume() {
        super.onResume()
        // Returning from app Settings with the permission now granted.
        if (SmsPermission.isGranted(this)) finishWith(true)
    }

    private fun onContinue() {
        if (SmsPermission.isGranted(this)) {
            finishWith(true)
            return
        }
        val permanentlyDenied = AppPrefs.wasSmsPermissionDenied(this) &&
                !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.SEND_SMS)
        if (permanentlyDenied) {
            // The system won't show the dialog again; send the user to App info instead.
            Toast.makeText(this, R.string.disclosure_open_settings_hint, Toast.LENGTH_LONG).show()
            SettingsIntents.openAppDetails(this)
        } else {
            requestSms.launch(Manifest.permission.SEND_SMS)
        }
    }

    private fun finishWith(granted: Boolean) {
        setResult(if (granted) RESULT_OK else RESULT_CANCELED)
        finish()
    }
}
