package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/**
 * One activity event: reading time for a day (`kind == "time"`) or a level change of a phrase
 * (`kind == "level"`). Independent of books and dictionary rows so deletion does not erase activity.
 * Encoded like the Swift struct: every non-optional key is always present, `entryID` is omitted when null.
 */
@Serializable
data class ActivityRecord(
    @Required @Serializable(with = UuidSerializer::class) val id: UUID = UUID.randomUUID(),
    val language: String,
    @Serializable(with = SecondsSince2001Serializer::class) val date: Instant,
    val kind: String,
    @Required val seconds: Double = 0.0,
    @Serializable(with = UuidSerializer::class) val entryID: UUID? = null,
    @Required val phrase: String = "",
    @Required val translation: String = "",
    @Required val fromLevel: Int = 0,
    @Required val toLevel: Int = 0,
    @Required val origin: String = "",
    @Required val reverted: Boolean = false,
) {
    val isPromotion: Boolean get() = kind == KIND_LEVEL && !reverted && toLevel > fromLevel

    val isValid: Boolean
        get() = language.isNotEmpty() && seconds.isFinite() && seconds >= 0 &&
            (
                (kind == KIND_TIME && seconds <= MAXIMUM_DAY_SECONDS && entryID == null) ||
                    (
                        kind == KIND_LEVEL && entryID != null && fromLevel in LEVELS && toLevel in LEVELS &&
                            fromLevel != toLevel && seconds == 0.0
                        )
                )

    companion object {
        const val KIND_TIME = "time"
        const val KIND_LEVEL = "level"

        /** Two days: a time record may span a midnight split plus a DST day. */
        const val MAXIMUM_DAY_SECONDS = 172_800.0
        private val LEVELS = 1..4
    }
}

/**
 * Where activity events live. The learning transactions insert level changes and roll them back
 * when the caller's save fails; the time recorder inserts and grows day rows; undo marks an event
 * reverted. The data layer backs it with the database; [InMemoryActivityEventStore] serves tests.
 */
interface ActivityEventStore {
    fun insert(record: ActivityRecord)
    fun delete(id: UUID)

    /** The not-reverted event of the entry at exactly this date, if any. */
    fun find(entryID: UUID, date: Instant): ActivityRecord?
    fun setReverted(id: UUID, reverted: Boolean)
    fun setSeconds(id: UUID, seconds: Double)
}

class InMemoryActivityEventStore : ActivityEventStore {
    private val records = LinkedHashMap<UUID, ActivityRecord>()

    val all: List<ActivityRecord> get() = records.values.toList()

    override fun insert(record: ActivityRecord) {
        records[record.id] = record
    }

    override fun delete(id: UUID) {
        records.remove(id)
    }

    override fun find(entryID: UUID, date: Instant): ActivityRecord? =
        records.values.firstOrNull { it.entryID == entryID && it.date == date && !it.reverted }

    override fun setReverted(id: UUID, reverted: Boolean) {
        records[id]?.let { records[id] = it.copy(reverted = reverted) }
    }

    override fun setSeconds(id: UUID, seconds: Double) {
        records[id]?.let { records[id] = it.copy(seconds = seconds) }
    }

    operator fun get(id: UUID): ActivityRecord? = records[id]
}
