package com.elias.autosms.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import com.elias.autosms.data.PhoneNumbers
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityGroupsBinding
import com.elias.autosms.databinding.ItemGroupBinding
import com.elias.autosms.databinding.ItemGroupMemberBinding
import com.elias.autosms.databinding.SheetGroupEditorBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** Dedicated Material 3 screen for creating, renaming, editing members of, and deleting groups. */
class GroupsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGroupsBinding
    private val dao by lazy { SmsScheduleDatabase.getDatabase(this).groupDao() }
    private lateinit var adapter: GroupAdapter
    private var groups: List<GroupWithCount> = emptyList()
    private val deviceCountryIso by lazy { PhoneNumbers.deviceCountryIso(this) }

    private var activeEditorSheet: BottomSheetDialog? = null
    private var pendingSheetContactHandler: ((name: String, number: String) -> Unit)? = null

    private val contactPickerLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    result.data?.data?.let { uri -> handleContactSelection(uri) }
                }
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityGroupsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.groups_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        adapter = GroupAdapter(
                memberCountFormatter = { memberCountText(this, it) },
                onOpen = { showGroupEditorSheet(it.toGroup()) },
                onEdit = { showGroupEditorSheet(it.toGroup()) },
                onDelete = { confirmDeleteGroup(it) }
        )
        binding.recyclerGroups.layoutManager = LinearLayoutManager(this)
        binding.recyclerGroups.adapter = adapter
        binding.fabAddGroup.setOnClickListener { showGroupEditorSheet(null) }

        dao.observeGroupsWithCount().observe(this) { list ->
            groups = list
            adapter.submitList(list)
            binding.emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onDestroy() {
        pendingSheetContactHandler = null
        activeEditorSheet?.dismiss()
        activeEditorSheet = null
        binding.recyclerGroups.adapter = null
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun openContactPicker() {
        val intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        try {
            contactPickerLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.error_contact_details), Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleContactSelection(uri: Uri) {
        try {
            val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (nameIndex != -1 && numberIndex != -1) {
                        val contactName = cursor.getString(nameIndex)
                        val rawNumber = cursor.getString(numberIndex)
                        val cleanNumber = rawNumber?.let { PhoneNumbers.sanitize(it) }
                        if (cleanNumber != null) {
                            val displayName = contactName?.trim().orEmpty().ifBlank { cleanNumber }
                            pendingSheetContactHandler?.invoke(displayName, cleanNumber)
                        } else {
                            Toast.makeText(this, getString(R.string.please_enter_valid_phone_number), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this, getString(R.string.error_contact_details), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, getString(R.string.error_contact_details), Toast.LENGTH_SHORT).show()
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

    /** Create ([existing] == null) or edit a group and its members using the Material 3 bottom sheet. */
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
            d.textSheetMemberCount.text = memberCountText(this, draftMembers.size)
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
            val cleanNumber = PhoneNumbers.sanitize(number)
            if (cleanNumber == null) {
                Toast.makeText(this, R.string.please_enter_valid_phone_number, Toast.LENGTH_SHORT).show()
                return false
            }
            val key = PhoneNumbers.dedupeKey(cleanNumber, deviceCountryIso)
            if (draftMembers.any { PhoneNumbers.dedupeKey(it.number, deviceCountryIso) == key }) {
                Toast.makeText(this, R.string.recipient_already_added, Toast.LENGTH_SHORT).show()
                return false
            }
            draftMembers += GroupMember(id = 0L, groupId = existing?.id ?: 0L, name = name.trim(), number = cleanNumber)
            renderMembers()
            return true
        }

        if (existing != null) {
            lifecycleScope.launch {
                val loaded = dao.getMembers(existing.id)
                if (isDestroyed || activeEditorSheet !== sheet) return@launch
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
            if (d.layoutInlineAddNumber.visibility == View.VISIBLE) {
                val pendingRaw = d.editInlineMemberNumber.text?.toString().orEmpty().trim()
                if (pendingRaw.isNotEmpty()) {
                    if (!isValidPhoneNumber(pendingRaw)) {
                        d.inputLayoutInlineMemberNumber.error = getString(R.string.please_enter_valid_phone_number)
                        return@setOnClickListener
                    }
                    if (!addDraftMember(d.editInlineMemberName.text?.toString().orEmpty(), pendingRaw)) {
                        d.inputLayoutInlineMemberNumber.error = getString(R.string.recipient_already_added)
                        return@setOnClickListener
                    }
                    d.editInlineMemberName.setText("")
                    d.editInlineMemberNumber.setText("")
                    d.inputLayoutInlineMemberNumber.error = null
                    d.layoutInlineAddNumber.visibility = View.GONE
                }
            }
            d.buttonSheetSave.isEnabled = false
            lifecycleScope.launch {
                try {
                    val savedId = if (existing == null) {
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
                    if (existing == null) {
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_CREATED_GROUP_ID, savedId))
                    }
                    if (!isDestroyed) sheet.dismiss()
                } catch (_: Exception) {
                    if (!isDestroyed) {
                        d.buttonSheetSave.isEnabled = true
                        Toast.makeText(this@GroupsActivity, R.string.group_error, Toast.LENGTH_LONG).show()
                    }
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
            val using = dao.countSchedulesUsing(group.id)
            if (isFinishing || isDestroyed) return@launch
            val message = if (using > 0) getString(R.string.group_delete_confirm_schedules, group.name, using)
                          else getString(R.string.group_delete_confirm, group.name)
            MaterialAlertDialogBuilder(this@GroupsActivity)
                    .setTitle(R.string.group_delete_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.delete_button) { _, _ ->
                        lifecycleScope.launch {
                            dao.deleteGroup(group.id)
                            if (!isDestroyed) {
                                Toast.makeText(this@GroupsActivity, R.string.group_deleted, Toast.LENGTH_SHORT).show()
                                onDeleted()
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel_button, null)
                    .show()
        }
    }

    private fun isValidPhoneNumber(phoneNumber: String): Boolean =
            PhoneNumbers.isValid(phoneNumber)

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class GroupAdapter(
            private val memberCountFormatter: (Int) -> String,
            private val onOpen: (GroupWithCount) -> Unit,
            private val onEdit: (GroupWithCount) -> Unit,
            private val onDelete: (GroupWithCount) -> Unit
    ) : ListAdapter<GroupWithCount, GroupAdapter.VH>(object : DiffUtil.ItemCallback<GroupWithCount>() {
        override fun areItemsTheSame(a: GroupWithCount, b: GroupWithCount) = a.id == b.id
        override fun areContentsTheSame(a: GroupWithCount, b: GroupWithCount) = a == b
    }) {
        class VH(val binding: ItemGroupBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                VH(ItemGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val g = getItem(position)
            holder.binding.textGroupName.text = g.name
            holder.binding.textGroupCount.text = memberCountFormatter(g.memberCount)
            holder.binding.viewColour.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(g.colour)
            }
            holder.binding.cardGroupItem.setOnClickListener { onOpen(g) }
            holder.binding.buttonRename.setOnClickListener { onEdit(g) }
            holder.binding.buttonDelete.setOnClickListener { onDelete(g) }
        }
    }

    companion object {
        const val EXTRA_CREATED_GROUP_ID = "created_group_id"

        fun memberCountText(context: Context, count: Int): String = when (count) {
            0 -> context.getString(R.string.group_member_count_none)
            1 -> context.getString(R.string.group_member_count_one)
            else -> context.getString(R.string.group_member_count, count)
        }

        fun intent(context: Context) = Intent(context, GroupsActivity::class.java)
    }
}
