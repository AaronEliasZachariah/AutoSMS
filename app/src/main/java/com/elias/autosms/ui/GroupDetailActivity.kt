package com.elias.autosms.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.elias.autosms.R
import com.elias.autosms.data.GroupMember
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityGroupDetailBinding
import com.elias.autosms.databinding.DialogAddMemberBinding
import com.elias.autosms.databinding.ItemGroupMemberBinding
import kotlinx.coroutines.launch

/** The people in one group: add via the system contact picker or by number, remove. */
class GroupDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGroupDetailBinding
    private val dao by lazy { SmsScheduleDatabase.getDatabase(this).groupDao() }
    private var groupId = 0L
    private var members: List<GroupMember> = emptyList()

    // ACTION_PICK on Phone.CONTENT_URI: the system contacts app returns the one row the
    // user taps and grants temporary read access, so READ_CONTACTS is not needed.
    private val contactPicker =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) result.data?.data?.let { readPickedContact(it) }
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        groupId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
        binding = ActivityGroupDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val adapter = MemberAdapter { removeMember(it) }
        binding.recyclerMembers.layoutManager = LinearLayoutManager(this)
        binding.recyclerMembers.adapter = adapter

        binding.buttonAddContact.setOnClickListener { openContactPicker() }
        binding.buttonAddNumber.setOnClickListener { showAddNumberDialog() }

        dao.observeGroup(groupId).observe(this) { group ->
            if (group == null) finish() else supportActionBar?.title = group.name
        }
        dao.observeMembers(groupId).observe(this) { list ->
            members = list
            adapter.submitList(list)
            binding.textMembersEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            val warn = list.size > LARGE_GROUP
            binding.textLargeWarning.visibility = if (warn) View.VISIBLE else View.GONE
            binding.textLargeWarning.text = getString(R.string.group_large_warning, LARGE_GROUP)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun openContactPicker() {
        val pick = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        try {
            contactPicker.launch(pick)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.error_contact_details, Toast.LENGTH_SHORT).show()
        }
    }

    private fun readPickedContact(uri: android.net.Uri) {
        try {
            val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (nameIdx == -1 || numberIdx == -1) {
                    Toast.makeText(this, R.string.error_contact_details, Toast.LENGTH_SHORT).show()
                    return
                }
                val number = c.getString(numberIdx)
                if (!number.isNullOrBlank()) addMember(c.getString(nameIdx).orEmpty(), number)
            }
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.error_retrieving_contact, e.message.orEmpty()), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddNumberDialog() {
        val d = DialogAddMemberBinding.inflate(LayoutInflater.from(this))
        val dialog = AlertDialog.Builder(this)
                .setTitle(R.string.group_add_number_title)
                .setView(d.root)
                .setPositiveButton(R.string.group_member_add, null)
                .setNegativeButton(R.string.cancel_button, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val number = d.editMemberNumber.text.toString().trim()
                if (number.count { it.isDigit() } < 3) {
                    d.inputLayoutMemberNumber.error = getString(R.string.please_enter_valid_phone_number)
                    return@setOnClickListener
                }
                if (addMember(d.editMemberName.text.toString().trim(), number)) dialog.dismiss()
                else d.inputLayoutMemberNumber.error = getString(R.string.recipient_already_added)
            }
        }
        dialog.show()
    }

    /** @return false if that number is already in the group. */
    private fun addMember(name: String, number: String): Boolean {
        val digits = number.filter { it.isDigit() }
        if (members.any { it.number.filter { c -> c.isDigit() } == digits }) {
            Toast.makeText(this, R.string.recipient_already_added, Toast.LENGTH_SHORT).show()
            return false
        }
        lifecycleScope.launch {
            dao.insertMember(GroupMember(groupId = groupId, name = name, number = number.trim()))
        }
        return true
    }

    private fun removeMember(m: GroupMember) {
        lifecycleScope.launch {
            dao.deleteMember(m.id)
            Toast.makeText(this@GroupDetailActivity, getString(R.string.group_member_removed, m.displayName), Toast.LENGTH_SHORT).show()
        }
    }

    private class MemberAdapter(private val onRemove: (GroupMember) -> Unit) :
            ListAdapter<GroupMember, MemberAdapter.VH>(object : DiffUtil.ItemCallback<GroupMember>() {
                override fun areItemsTheSame(a: GroupMember, b: GroupMember) = a.id == b.id
                override fun areContentsTheSame(a: GroupMember, b: GroupMember) = a == b
            }) {
        class VH(val binding: ItemGroupMemberBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                VH(ItemGroupMemberBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val m = getItem(position)
            holder.binding.textMemberName.text = m.displayName
            holder.binding.textMemberNumber.text = m.number
            holder.binding.textMemberNumber.visibility = if (m.name.isBlank()) View.GONE else View.VISIBLE
            holder.binding.buttonRemove.setOnClickListener { onRemove(m) }
        }
    }

    companion object {
        private const val EXTRA_GROUP_ID = "groupId"
        /** Above this many recipients we warn about carrier charges and limits. */
        const val LARGE_GROUP = 30

        fun intent(context: Context, groupId: Long) =
                Intent(context, GroupDetailActivity::class.java).putExtra(EXTRA_GROUP_ID, groupId)
    }
}
