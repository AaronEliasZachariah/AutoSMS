package com.elias.autosms.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import com.elias.autosms.R
import com.elias.autosms.data.MergeTags
import com.elias.autosms.data.Recipient
import com.elias.autosms.databinding.ItemReminderRecipientBinding
import com.elias.autosms.databinding.SheetReminderRecipientsBinding
import com.elias.autosms.utils.SmsFallbackNotifier
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * In-app list opened from a Reminder Mode overflow notification (>20 recipients),
 * letting the user compose an individual prefilled SMS for every recipient.
 */
class ReminderRecipientsSheet : BottomSheetDialogFragment() {

    private var _binding: SheetReminderRecipientsBinding? = null
    private val binding get() = _binding!!
    private val openedIndices = HashSet<Int>()

    override fun getTheme(): Int = R.style.ThemeOverlay_AutoSMS_BottomSheetDialog

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getIntArray(STATE_OPENED_INDICES)?.forEach { openedIndices += it }
    }

    override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View {
        _binding = SheetReminderRecipientsBinding.inflate(inflater, container, false)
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

        val args = arguments
        val title = args?.getString(ARG_TITLE).orEmpty()
        val message = args?.getString(ARG_MESSAGE).orEmpty()
        val isGroup = args?.getBoolean(ARG_IS_GROUP, false) ?: false
        val recipients =
                args?.let {
                    BundleCompat.getParcelableArrayList(it, ARG_RECIPIENTS, Recipient::class.java)
                }
                        ?: emptyList()

        binding.textReminderSheetTitle.text =
                if (title.isNotBlank()) title else getString(R.string.reminder_sheet_title)
        binding.buttonReminderDone.setOnClickListener { dismiss() }

        val container = binding.layoutReminderRecipientsContainer
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)

        recipients.forEachIndexed { index, recipient ->
            val row = ItemReminderRecipientBinding.inflate(inflater, container, false)
            row.textRecipientName.text = recipient.name
            row.textRecipientNumber.text = recipient.number
            row.textRecipientNumber.visibility =
                    if (recipient.name == recipient.number) View.GONE else View.VISIBLE

            val updateButtonLabel = {
                row.buttonComposeRecipient.setText(
                        if (index in openedIndices) R.string.reminder_sheet_opened
                        else R.string.fallback_notification_action
                )
            }
            updateButtonLabel()

            row.buttonComposeRecipient.setOnClickListener {
                val text = if (isGroup) MergeTags.apply(message, recipient.name) else message
                val intent = SmsFallbackNotifier.buildComposeIntent(recipient.number, text)
                try {
                    startActivity(intent)
                    openedIndices += index
                    updateButtonLabel()
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(
                            requireContext(),
                            R.string.no_sms_app_found,
                            Toast.LENGTH_SHORT
                    ).show()
                }
            }
            container.addView(row.root)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntArray(STATE_OPENED_INDICES, openedIndices.toIntArray())
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "ReminderRecipientsSheet"
        private const val ARG_TITLE = "title"
        private const val ARG_MESSAGE = "message"
        private const val ARG_IS_GROUP = "is_group"
        private const val ARG_RECIPIENTS = "recipients"
        private const val STATE_OPENED_INDICES = "opened_indices"

        fun show(
                fm: FragmentManager,
                title: String,
                message: String,
                isGroup: Boolean,
                recipients: ArrayList<Recipient>
        ) {
            if (fm.isStateSaved) return
            (fm.findFragmentByTag(TAG) as? ReminderRecipientsSheet)?.dismissAllowingStateLoss()
            ReminderRecipientsSheet()
                    .apply {
                        arguments =
                                bundleOf(
                                        ARG_TITLE to title,
                                        ARG_MESSAGE to message,
                                        ARG_IS_GROUP to isGroup,
                                        ARG_RECIPIENTS to recipients
                                )
                    }
                    .show(fm, TAG)
        }
    }
}
