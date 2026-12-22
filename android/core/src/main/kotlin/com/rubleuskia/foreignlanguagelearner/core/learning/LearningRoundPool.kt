package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/**
 * Builds a round: phrases missed in listening first, then due reviews (lowest level first),
 * new phrases capped at a third of the round while reviews remain, and at most two learnt
 * phrases whose 30-day check is due. Leftover space is filled with whatever is still eligible.
 */
object LearningRoundPool {
    const val LEARNT_PER_ROUND = 2
    private const val NEW_SHARE = 3
    private val REVIEW_LEVELS = 2..3

    fun <T : LearningEntry> entries(
        entries: List<T>,
        limit: Int = Int.MAX_VALUE,
        ignoreCooldown: Boolean = false,
        now: Instant = Instant.now(),
        preferences: PreferenceStore? = null,
        random: Random = Random.Default,
    ): List<T> {
        val cap = maxOf(0, limit)
        val seen = HashSet<UUID>()
        val eligible = entries.filter { it.isReviewEligible && seen.add(it.id) }
        val missed = ListeningMisses.ids(preferences)
        fun ready(entry: LearningEntry) = ignoreCooldown || LearningCooldown.isReady(entry, now, preferences)
        val misses = eligible.filter { it.id in missed && it.learningLevel < LearningLevel.LEARNT }.shuffled(random)
        val rest = eligible.filter { it.id !in missed }
        val reviews = REVIEW_LEVELS.flatMap { level ->
            rest.filter { it.learningLevel == level && ready(it) }.shuffled(
                random,
            )
        }
        val new = rest.filter { it.learningLevel == LearningLevel.NEW && ready(it) }.shuffled(random)
        // Learnt phrases always wait for their own interval, even when cooldown is ignored.
        val learnt = rest.filter { it.learningLevel == LearningLevel.LEARNT && LearningCooldown.isReady(it, now, preferences) }
            .shuffled(random).take(LEARNT_PER_ROUND)
        // About a third of the round goes to new phrases so reviews never crowd them out.
        val newQuota =
            minOf(new.size, if (reviews.isEmpty() && misses.isEmpty()) new.size else maxOf(1, cap / NEW_SHARE))
        val reviewRoom = maxOf(0, cap - misses.size - newQuota)
        val ordered = misses + reviews.take(reviewRoom) + new.take(newQuota) + learnt +
            reviews.drop(reviewRoom) + new.drop(newQuota)
        return ordered.take(cap)
    }

    /** The number a round can hold now: everything ready below learnt plus the learnt quota. */
    fun availableCount(
        entries: List<LearningEntry>,
        ignoreCooldown: Boolean = false,
        now: Instant = Instant.now(),
        preferences: PreferenceStore? = null,
    ): Int = entries(entries, ignoreCooldown = ignoreCooldown, now = now, preferences = preferences).size
}

/** Phrases answered wrongly in listening practice; they open the next practice round. */
object ListeningMisses {
    const val KEY = "learning.listening-misses.v1"

    fun ids(preferences: PreferenceStore?): Set<UUID> =
        (preferences?.stringList(KEY) ?: emptyList()).mapNotNull(UuidSerializer::parseOrNull).toSet()

    fun add(id: UUID, preferences: PreferenceStore) {
        val values = ids(preferences) + id
        preferences.set(KEY, values.map(UuidSerializer::format).sorted())
    }

    fun remove(id: UUID, preferences: PreferenceStore) {
        val values = ids(preferences)
        if (id !in values) return
        preferences.set(KEY, (values - id).map(UuidSerializer::format).sorted())
    }
}
