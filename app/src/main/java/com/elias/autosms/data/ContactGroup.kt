package com.elias.autosms.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A named set of people that a schedule can send to (each member gets their own SMS). */
@kotlinx.parcelize.Parcelize
@Entity(tableName = "contact_groups")
data class ContactGroup(
        @PrimaryKey(autoGenerate = true) val id: Long = 0,
        val name: String,
        /** ARGB colour used for the chip on schedule cards. */
        val colour: Int,
        val createdAt: Long = System.currentTimeMillis()
) : android.os.Parcelable

@kotlinx.parcelize.Parcelize
@Entity(
        tableName = "group_members",
        foreignKeys = [ForeignKey(
                entity = ContactGroup::class,
                parentColumns = ["id"],
                childColumns = ["groupId"],
                onDelete = ForeignKey.CASCADE
        )],
        indices = [Index("groupId")]
)
data class GroupMember(
        @PrimaryKey(autoGenerate = true) val id: Long = 0,
        val groupId: Long,
        /** Display name; may be blank for a manually typed number. */
        val name: String,
        val number: String
) : android.os.Parcelable {
    val displayName: String get() = name.ifBlank { number }
}

/** A group row plus how many people are in it (for lists). */
data class GroupWithCount(
        val id: Long,
        val name: String,
        val colour: Int,
        val createdAt: Long,
        val memberCount: Int
) {
    fun toGroup() = ContactGroup(id, name, colour, createdAt)
}

object GroupColours {
    /** Above this many recipients we warn about carrier charges and limits. */
    const val LARGE_GROUP_THRESHOLD = 30

    /** Preset palette offered when creating a group. */
    val PRESETS: IntArray = intArrayOf(
            0xFF1E88E5.toInt(), // blue
            0xFF43A047.toInt(), // green
            0xFFF4511E.toInt(), // orange
            0xFF8E24AA.toInt(), // purple
            0xFFE53935.toInt(), // red
            0xFF00897B.toInt(), // teal
            0xFFFDD835.toInt(), // yellow
            0xFF6D4C41.toInt()  // brown
    )

    /** Black or white, whichever reads better on [background]. */
    fun onColour(background: Int): Int {
        val r = (background shr 16) and 0xFF
        val g = (background shr 8) and 0xFF
        val b = background and 0xFF
        val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if (luminance > 0.6) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
}
