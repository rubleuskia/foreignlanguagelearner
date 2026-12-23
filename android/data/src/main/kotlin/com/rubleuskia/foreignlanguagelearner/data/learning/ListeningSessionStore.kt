package com.rubleuskia.foreignlanguagelearner.data.learning

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioRequest
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningLocalChoices
import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryListing
import com.rubleuskia.foreignlanguagelearner.data.dictionary.audioSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/** One listening card: the phrase to hear, its answer, the audio clip and the offline answer options. */
data class ListeningCard(
    val entryID: UUID,
    val request: ListeningRequest,
    val audio: PhraseAudioSource,
    /** Translations of other dictionary phrases: offline answer options. */
    val localDistractors: List<String>,
) {
    val phrase: String get() = request.phrase
    val answer: String get() = request.dictionaryTranslation
}

/** The answer options of a card: the generated or offline set, or none when the dictionary is too small. */
sealed interface ListeningOptions {
    data class Ready(val correct: String, val options: List<String>) : ListeningOptions

    data object Unavailable : ListeningOptions
}

/**
 * Listening practice over the dictionary (`ListeningPracticeView.swift`): up to [CARD_LIMIT] random phrases with a
 * translation and a resolvable audio clip; the choices come from the [ListeningChoicesGateway] when cloud analysis
 * is enabled and the language pair is supported, otherwise (or when the request fails) from translations of other
 * phrases. It never changes levels, checkpoints or activity history; a wrong answer only records a listening miss.
 */
class ListeningSessionStore(
    private val database: ProfileDatabase,
    private val settings: ProfileSettings,
    private val environment: PhraseAudioEnvironment,
    private val gateway: ListeningChoicesGateway,
    private val cloudAnalysisEnabled: suspend () -> Boolean,
    private val random: Random = Random.Default,
) {
    /** Resolves the cards off the main thread, as the detached task of the iOS view does. */
    suspend fun prepare(language: String): List<ListeningCard> {
        val stored = DictionaryListing.inLanguage(database.dictionaryEntries().all(), language)
        val items = database.learningItems().all().map { it.audioSnapshot() }
        return withContext(Dispatchers.Default) {
            val translated = stored.filter { it.hasTranslation }
            val translations = translated.map { it.id to SwiftText.trimWhitespaceAndNewlines(it.translationText.orEmpty()) }
            val cards = ArrayList<ListeningCard>()
            for (entry in translated.shuffled(random)) {
                coroutineContext.ensureActive()
                val audio = PhraseAudioRequest(entry.audioSnapshot(), items).resolve(environment) ?: continue
                val request = entry.listeningRequest()
                val others = translations.filter { it.first != entry.id }.map { it.second }
                cards.add(
                    ListeningCard(
                        entryID = entry.id,
                        request = request,
                        audio = audio,
                        localDistractors = ListeningLocalChoices.distractors(
                            request.dictionaryTranslation,
                            others,
                            random,
                        ),
                    ),
                )
                if (cards.size == CARD_LIMIT) break
            }
            cards
        }
    }

    /**
     * The generated choices when contextual analysis is configured; otherwise, or when the request fails,
     * translations of other dictionary phrases so the round works offline.
     */
    suspend fun options(card: ListeningCard): ListeningOptions {
        if (cloudAnalysisEnabled() && card.request.isSupported) {
            try {
                val generated = gateway.choices(card.request)
                return ListeningOptions.Ready(
                    generated.correct,
                    (listOf(generated.correct) + generated.distractors).shuffled(random),
                )
            } catch (_: ContextAnalysisException) {
                // Fall through to the offline options.
            }
        }
        if (card.localDistractors.size < ListeningLocalChoices.COUNT) return ListeningOptions.Unavailable
        return ListeningOptions.Ready(card.answer, (listOf(card.answer) + card.localDistractors).shuffled(random))
    }

    /** A wrong answer puts the phrase at the start of the next practice round (`ListeningMisses.add`). */
    suspend fun recordMiss(entryID: UUID) {
        val preferences = PreferenceSnapshot.of(settings.store)
        ListeningMisses.add(entryID, preferences)
        preferences.commit(settings.store)
    }

    companion object {
        const val CARD_LIMIT = 10

        fun DictionaryEntryEntity.listeningRequest(): ListeningRequest = ListeningRequest(
            phrase = text,
            dictionaryTranslation = translationText.orEmpty(),
            sourceLanguage = sourceLanguageCode,
            targetLanguage = targetLanguageCode,
        )
    }
}
