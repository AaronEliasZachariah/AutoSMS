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

    private var draftState: (() -> Bundle)? = null
    private var prompt: androidx.appcompat.app.AlertDialog? = null
    private var createdId = 0L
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

        createdId = savedInstanceState?.getLong("createdId") ?: 0L
        val draft = savedInstanceState?.getBundle("editor")
        if (draft != null) {
            showGroupEditorSheet(androidx.core.os.BundleCompat.getParcelable(draft, "group", ContactGroup::class.java), draft)
        } else if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_START_CREATE, false)) {
            showGroupEditorSheet(null)
        }
        dao.observeGroupsWithCount().observe(this) { list ->
            groups = list
            adapter.submitList(list)
            binding.emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBundle("editor", draftState?.invoke())
        out.putLong("createdId", createdId)
    }

    override fun onDestroy() {
        prompt?.dismiss()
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
                                ?: Toast.makeText(this, R.string.error_contact_details, Toast.LENGTH_SHORT).show()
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
    private fun showGroupEditorSheet(existing: ContactGroup?, draft: Bundle? = null) {
        activeEditorSheet?.dismiss()
        val sheet = BottomSheetDialog(this, R.style.ThemeOverlay_AutoSMS_BottomSheetDialog)
        activeEditorSheet = sheet
        val d = SheetGroupEditorBinding.inflate(layoutInflater)
        sheet.setContentView(d.root)
        d.root.applySheetInsets()
        d.buttonSheetAddContact.stackRowIfNeeded()
        d.buttonInlineAdd.stackRowIfNeeded()
        d.buttonSheetSave.stackRowIfNeeded()
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        d.textSheetTitle.setText(
                if (existing == null) R.string.group_editor_create_title
                else R.string.group_editor_edit_title
        )
        existing?.let { d.editSheetGroupName.setText(it.name) }

        draft?.let {
            d.editSheetGroupName.setText(it.getString("name"))
            d.editInlineMemberName.setText(it.getString("pendingName"))
            d.editInlineMemberNumber.setText(it.getString("pendingNumber"))
            if (it.getBoolean("inline")) d.layoutInlineAddNumber.visibility = View.VISIBLE
        }
        var selectedColour = draft?.getInt("colour") ?: existing?.colour ?: GroupColours.PRESETS[0]
        val swatches = mutableListOf<View>()
        fun paintSwatches() {
            swatches.forEachIndexed { i, v ->
                val c = GroupColours.PRESETS[i]
                v.isSelected = c == selectedColour
                v.background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    if (c == selectedColour) setStroke(dp(3), getColor(R.color.swatch_selected_ring))
                }, dp(6))
            }
        }
        GroupColours.PRESETS.forEachIndexed { index, c ->
            val swatch = View(this).apply {
                layoutParams = ViewGroup.MarginLayoutParams(dp(48), dp(48))
                contentDescription = resources.getStringArray(R.array.colour_names)[index]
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
                row.textMemberName.textDirection = if (m.name.isBlank()) View.TEXT_DIRECTION_LTR else View.TEXT_DIRECTION_FIRST_STRONG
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

        var ready = existing == null || draft?.getBoolean("loaded") == true
        if (draft != null && ready) {
            originalMemberIds += (draft.getLongArray("ids") ?: longArrayOf()).toList()
            draftMembers += androidx.core.os.BundleCompat.getParcelableArrayList(draft, "members", GroupMember::class.java).orEmpty()
            renderMembers()
        } else if (existing != null) {
            d.buttonSheetAddContact.isEnabled = false
            d.buttonSheetAddNumber.isEnabled = false
            d.buttonSheetSave.isEnabled = false
            lifecycleScope.launch {
                val loaded = dao.getMembers(existing.id)
                if (isDestroyed || activeEditorSheet !== sheet) return@launch
                originalMemberIds += loaded.map { it.id }
                draftMembers.clear()
                draftMembers.addAll(loaded)
                ready = true
                d.buttonSheetSave.isEnabled = true
                d.buttonSheetAddContact.isEnabled = true
                d.buttonSheetAddNumber.isEnabled = true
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

        draftState = {
            Bundle().apply {
                putParcelable("group", existing)
                putBoolean("loaded", ready)
                putString("name", d.editSheetGroupName.text.toString())
                putInt("colour", selectedColour)
                putParcelableArrayList("members", ArrayList(draftMembers))
                putLongArray("ids", originalMemberIds.toLongArray())
                putString("pendingName", d.editInlineMemberName.text.toString())
                putString("pendingNumber", d.editInlineMemberNumber.text.toString())
                putBoolean("inline", d.layoutInlineAddNumber.visibility == View.VISIBLE)
            }
        }
        fun closeEditor() {
            val dirty = d.editSheetGroupName.text.toString() != existing?.name.orEmpty() ||
                    selectedColour != (existing?.colour ?: GroupColours.PRESETS[0]) ||
                    draftMembers.map { it.id }.toSet() != originalMemberIds ||
                    !d.editInlineMemberNumber.text.isNullOrBlank() || !d.editInlineMemberName.text.isNullOrBlank()
            if (!dirty) sheet.dismiss()
            else prompt = MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.discard_title)
                    .setNegativeButton(R.string.cancel_button, null)
                    .setPositiveButton(R.string.discard) { _, _ -> sheet.dismiss() }.show()
        }
        sheet.setCancelable(false)
        sheet.setCanceledOnTouchOutside(false)
        sheet.behavior.isDraggable = false
        sheet.setOnKeyListener { _, key, event ->
            if (key != android.view.KeyEvent.KEYCODE_BACK) false else {
                if (event.action == android.view.KeyEvent.ACTION_UP) closeEditor()
                true
            }
        }
        d.buttonSheetCancel.setOnClickListener { closeEditor() }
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
                    val savedId = dao.saveGroup(
                            existing?.copy(name = name, colour = selectedColour)
                                    ?: ContactGroup(name = name, colour = selectedColour),
                            draftMembers.toList(), originalMemberIds.toSet())
                    if (existing == null) {
                        createdId = savedId
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_CREATED_GROUP_ID, savedId))
                    }
                    if (!isDestroyed) sheet.dismiss()
                    if (intent.getBooleanExtra(EXTRA_START_CREATE, false)) finish()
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
                draftState = null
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
            prompt = MaterialAlertDialogBuilder(this@GroupsActivity)
                    .setTitle(R.string.group_delete_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.delete_button) { _, _ ->
                        lifecycleScope.launch {
                            dao.deleteGroup(group.id)
                            if (createdId == group.id) setResult(RESULT_CANCELED)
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
        const val EXTRA_START_CREATE = "start_create"
        const val EXTRA_CREATED_GROUP_ID = "created_group_id"

        fun memberCountText(context: Context, count: Int): String = when (count) {
            0 -> context.getString(R.string.group_member_count_none)
            1 -> context.getString(R.string.group_member_count_one)
            else -> context.getString(R.string.group_member_count, count)
        }

        fun intent(context: Context) = Intent(context, GroupsActivity::class.java)
    }
}
