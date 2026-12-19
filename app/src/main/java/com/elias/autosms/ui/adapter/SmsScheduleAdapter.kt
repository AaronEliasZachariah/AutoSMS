package com.elias.autosms.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.elias.autosms.R
import com.elias.autosms.utils.ScheduleRow
import android.content.res.ColorStateList
import com.elias.autosms.data.GroupColours
import com.elias.autosms.data.GroupWithCount
import com.elias.autosms.data.SmsSchedule
import com.google.android.material.color.MaterialColors
import com.elias.autosms.databinding.ItemSmsScheduleBinding

class SmsScheduleAdapter(
        private val onToggleClick: (SmsSchedule, Boolean) -> Unit,
        private val onEditClick: (SmsSchedule) -> Unit,
        private val onDeleteClick: (SmsSchedule) -> Unit
) : ListAdapter<ScheduleRow, SmsScheduleAdapter.SmsScheduleViewHolder>(DiffCallback) {

    object DiffCallback : DiffUtil.ItemCallback<ScheduleRow>() {
        override fun areItemsTheSame(oldItem: ScheduleRow, newItem: ScheduleRow): Boolean {
            return oldItem.schedule.id == newItem.schedule.id
        }

        override fun areContentsTheSame(oldItem: ScheduleRow, newItem: ScheduleRow): Boolean {
            return oldItem == newItem
        }
    }

    private var groups: Map<Long, GroupWithCount> = emptyMap()

    /** Current groups, for the name/colour chip on schedules that send to a group. */
    fun setGroups(list: List<GroupWithCount>) {
        groups = list.associateBy { it.id }
        // Only group rows depend on this; the list is small so a full rebind is fine.
        notifyItemRangeChanged(0, itemCount)
    }

    class SmsScheduleViewHolder(private val binding: ItemSmsScheduleBinding) :
            RecyclerView.ViewHolder(binding.root) {

        fun bind(
                row: ScheduleRow,
                group: GroupWithCount?,
                onToggleClick: (SmsSchedule, Boolean) -> Unit,
                onEditClick: (SmsSchedule) -> Unit,
                onDeleteClick: (SmsSchedule) -> Unit
        ) {
            val schedule = row.schedule
            binding.apply {
                textMonth.text = row.heading
                textMonth.visibility = if (row.heading == null) View.GONE else View.VISIBLE
                androidx.core.view.ViewCompat.setAccessibilityHeading(textMonth, true)
                val ctx = binding.root.context
                if (schedule.groupId == null) {
                    textContactName.text = schedule.recipientSummary()
                    textPhoneNumber.text = schedule.phoneSummary()
                    chipGroup.visibility = View.GONE
                } else {
                    chipGroup.visibility = View.VISIBLE
                    if (group != null) {
                        textContactName.text = group.name
                        textPhoneNumber.text = ctx.resources.getQuantityString(R.plurals.group_member_count, group.memberCount, group.memberCount)
                        val bg = group.colour
                        chipGroup.text = group.name
                        chipGroup.chipBackgroundColor = ColorStateList.valueOf(bg)
                        chipGroup.setTextColor(GroupColours.onColour(bg))
                    } else {
                        // Group was deleted: this schedule will skip and notify when it fires.
                        textContactName.text = schedule.contactName
                        textPhoneNumber.text = ctx.getString(R.string.group_deleted_label)
                        chipGroup.text = ctx.getString(R.string.group_deleted_label)
                        chipGroup.chipBackgroundColor =
                                ColorStateList.valueOf(MaterialColors.getColor(chipGroup, com.google.android.material.R.attr.colorErrorContainer))
                        chipGroup.setTextColor(MaterialColors.getColor(chipGroup, com.google.android.material.R.attr.colorOnErrorContainer))
                    }
                }
                textMessage.text = schedule.message
                textTime.text = row.label
                switchEnabled.contentDescription = ctx.getString(R.string.switch_for, textContactName.text, textTime.text)
                buttonEdit.contentDescription = ctx.getString(R.string.edit_for, textContactName.text)
                buttonDelete.contentDescription = ctx.getString(R.string.delete_for, textContactName.text)

                // Remove previous listener to prevent memory leaks
                switchEnabled.setOnCheckedChangeListener(null)
                switchEnabled.isChecked = schedule.isEnabled

                // Apply visual feedback for enabled/disabled state
                val alpha = if (schedule.isEnabled) 1.0f else 0.5f
                textContactName.alpha = alpha
                textPhoneNumber.alpha = alpha
                textMessage.alpha = alpha
                textTime.alpha = alpha

                // Set listeners after setting the checked state to prevent unwanted callbacks
                switchEnabled.setOnCheckedChangeListener { _, checked -> onToggleClick(schedule, checked) }

                buttonEdit.setOnClickListener { onEditClick(schedule) }

                buttonDelete.setOnClickListener { onDeleteClick(schedule) }

                // Recurring Info Logic
                layoutRecurringInfo.visibility = android.view.View.VISIBLE

                if (schedule.isRecurring) {
                    iconRecurring.visibility = android.view.View.VISIBLE
                    // use string resources so "Every X Days" / "One Time" can be localized.
                    val frequencyText = if (schedule.frequency == SmsSchedule.FREQUENCY_CUSTOM) {
                        val unit = if (schedule.periodUnit == SmsSchedule.UNIT_HOURS)
                            R.plurals.every_hours else R.plurals.every_days
                        ctx.resources.getQuantityString(unit, schedule.period, schedule.period)
                    } else {
                        val index = listOf(SmsSchedule.FREQUENCY_HOURLY, SmsSchedule.FREQUENCY_DAILY,
                                SmsSchedule.FREQUENCY_WEEKLY, SmsSchedule.FREQUENCY_MONTHLY,
                                SmsSchedule.FREQUENCY_YEARLY).indexOf(schedule.frequency)
                        ctx.resources.getStringArray(R.array.frequency_options).getOrNull(index) ?: schedule.frequency
                    }
                    textFrequency.text = frequencyText
                } else {
                    iconRecurring.visibility = android.view.View.GONE
                    textFrequency.text = binding.root.context.getString(R.string.one_time)
                }
            }
        }

        fun unbind() {
            // Clear listeners to prevent memory leaks
            binding.switchEnabled.setOnCheckedChangeListener(null)
            binding.buttonEdit.setOnClickListener(null)
            binding.buttonDelete.setOnClickListener(null)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SmsScheduleViewHolder {
        val binding =
                ItemSmsScheduleBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return SmsScheduleViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SmsScheduleViewHolder, position: Int) {
        val item = getItem(position)
        holder.bind(item, item.schedule.groupId?.let { groups[it] }, onToggleClick, onEditClick, onDeleteClick)
    }

    override fun onViewRecycled(holder: SmsScheduleViewHolder) {
        super.onViewRecycled(holder)
        // Clean up resources when view is recycled
        holder.unbind()
    }
}
