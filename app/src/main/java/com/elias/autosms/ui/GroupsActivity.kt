package com.elias.autosms.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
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
import com.elias.autosms.data.ContactGroup
import com.elias.autosms.data.GroupColours
import com.elias.autosms.data.GroupWithCount
import com.elias.autosms.data.SmsScheduleDatabase
import com.elias.autosms.databinding.ActivityGroupsBinding
import com.elias.autosms.databinding.DialogGroupEditBinding
import com.elias.autosms.databinding.ItemGroupBinding
import kotlinx.coroutines.launch

/** Lists saved groups: create, rename (and recolour), delete, and open one to edit its people. */
class GroupsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGroupsBinding
    private val dao by lazy { SmsScheduleDatabase.getDatabase(this).groupDao() }
    private lateinit var adapter: GroupAdapter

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
                onOpen = { startActivity(GroupDetailActivity.intent(this, it.id)) },
                onRename = { showEditDialog(it.toGroup()) },
                onDelete = { confirmDelete(it) }
        )
        binding.recyclerGroups.layoutManager = LinearLayoutManager(this)
        binding.recyclerGroups.adapter = adapter
        binding.fabAddGroup.setOnClickListener { showEditDialog(null) }

        dao.observeGroupsWithCount().observe(this) { groups ->
            adapter.submitList(groups)
            binding.emptyView.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    /** Create ([existing] == null) or rename/recolour a group. */
    private fun showEditDialog(existing: ContactGroup?) {
        val dialogBinding = DialogGroupEditBinding.inflate(LayoutInflater.from(this))
        var colour = existing?.colour ?: GroupColours.PRESETS[0]
        existing?.let { dialogBinding.editGroupName.setText(it.name) }

        val swatches = mutableListOf<View>()
        fun paint() = swatches.forEachIndexed { i, v ->
            val c = GroupColours.PRESETS[i]
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                if (c == colour) setStroke(dp(3), getColor(R.color.swatch_selected_ring))
            }
        }
        GroupColours.PRESETS.forEachIndexed { i, c ->
            val v = View(this).apply {
                layoutParams = ViewGroup.MarginLayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) }
                contentDescription = getString(R.string.group_colour_label)
                setOnClickListener { colour = c; paint() }
            }
            swatches += v
            dialogBinding.layoutColours.addView(v)
        }
        paint()

        val dialog = AlertDialog.Builder(this)
                .setTitle(if (existing == null) R.string.group_new else R.string.group_rename)
                .setView(dialogBinding.root)
                .setPositiveButton(R.string.group_save, null)
                .setNegativeButton(R.string.cancel_button, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = dialogBinding.editGroupName.text.toString().trim()
                if (name.isEmpty()) {
                    dialogBinding.inputLayoutGroupName.error = getString(R.string.group_name_required)
                    return@setOnClickListener
                }
                dialog.dismiss()
                save(existing, name, colour)
            }
        }
        dialog.show()
    }

    private fun save(existing: ContactGroup?, name: String, colour: Int) {
        lifecycleScope.launch {
            try {
                if (existing == null) {
                    val id = dao.insertGroup(ContactGroup(name = name, colour = colour))
                    // Straight to the new group so people can be added.
                    startActivity(GroupDetailActivity.intent(this@GroupsActivity, id))
                } else {
                    dao.updateGroup(existing.copy(name = name, colour = colour))
                }
            } catch (e: Exception) {
                Toast.makeText(this@GroupsActivity, R.string.group_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmDelete(group: GroupWithCount) {
        lifecycleScope.launch {
            val using = dao.countSchedulesUsing(group.id)
            val message = if (using > 0) getString(R.string.group_delete_confirm_schedules, group.name, using)
                          else getString(R.string.group_delete_confirm, group.name)
            AlertDialog.Builder(this@GroupsActivity)
                    .setTitle(R.string.group_delete_title)
                    .setMessage(message)
                    .setPositiveButton(R.string.delete_button) { _, _ ->
                        lifecycleScope.launch {
                            dao.deleteGroup(group.id)
                            Toast.makeText(this@GroupsActivity, R.string.group_deleted, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.cancel_button, null)
                    .show()
        }
    }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private class GroupAdapter(
            private val onOpen: (GroupWithCount) -> Unit,
            private val onRename: (GroupWithCount) -> Unit,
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
            val ctx = holder.binding.root.context
            holder.binding.textGroupName.text = g.name
            holder.binding.textGroupCount.text = memberCountText(ctx, g.memberCount)
            holder.binding.viewColour.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(g.colour)
            }
            holder.binding.root.setOnClickListener { onOpen(g) }
            holder.binding.buttonRename.setOnClickListener { onRename(g) }
            holder.binding.buttonDelete.setOnClickListener { onDelete(g) }
        }
    }

    companion object {
        fun memberCountText(context: Context, count: Int): String = when (count) {
            0 -> context.getString(R.string.group_member_count_none)
            1 -> context.getString(R.string.group_member_count_one)
            else -> context.getString(R.string.group_member_count, count)
        }

        fun intent(context: Context) = Intent(context, GroupsActivity::class.java)
    }
}
