package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import kotlinx.coroutines.CompletableDeferred
import java.util.UUID

/** An on-device translator whose answers the test scripts: installed pairs, a gate to hold a job, failures. */
class FakeTranslator : OnDeviceTranslator {
    val installed = HashSet<String>()
    val unsupported = HashSet<String>()
    val translated = ArrayList<String>()
    var failure: TranslationUnavailable? = null
    var gate: CompletableDeferred<Unit>? = null
    var answer: (String) -> String = { "$it (ru)" }

    private fun key(source: String, target: String) = "$source>$target"

    fun install(source: String = "pl", target: String = "ru") {
        installed.add(key(source, target))
    }

    override suspend fun availability(sourceLanguage: String, targetLanguage: String): LanguageAvailability = when {
        key(sourceLanguage, targetLanguage) in unsupported -> LanguageAvailability.UNSUPPORTED
        key(sourceLanguage, targetLanguage) in installed -> LanguageAvailability.INSTALLED
        else -> LanguageAvailability.SUPPORTED
    }

    override suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String): String {
        gate?.await()
        failure?.let { throw it }
        translated.add(text)
        return answer(text)
    }

    override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String, allowCellular: Boolean) {
        failure?.let { throw it }
        install(sourceLanguage, targetLanguage)
    }
}

/** A contextual gateway that answers with a scripted result, holds until released, or fails. */
class FakeContextGateway : ContextAnalysisGateway {
    val requests = ArrayList<ContextAnalysisRequest>()
    var result: (ContextAnalysisRequest) -> ContextualPhraseResult = { ContextualPhraseResult("перевод", "объяснение") }
    var failure: ContextAnalysisException? = null
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult {
        requests.add(request)
        gate?.await()
        failure?.let { throw it }
        return result(request)
    }
}

/**
 * The backend of the page requests: one translation for each sentence, "перевод: <sentence>" unless [result] says
 * otherwise. [pages] is what was asked, request by request.
 */
class FakePageGateway : PageTranslationGateway {
    val pages = ArrayList<List<String>>()
    var result: (String) -> String = { "перевод: $it" }
    var failure: ContextAnalysisException? = null

    /** How many requests are answered before [failure] is. */
    var answeredFirst = 0
    var gate: CompletableDeferred<Unit>? = null

    /** Every sentence asked for, in order. */
    val sentences: List<String> get() = pages.flatten()

    override suspend fun translate(request: PageTranslationRequest): List<String> {
        pages.add(request.sentences)
        gate?.await()
        if (pages.size > answeredFirst) failure?.let { throw it }
        return request.sentences.map(result)
    }
}

object TestEntries {
    fun item(title: String = "Book", language: String = "pl"): LearningItemEntity = LearningItemEntity(
        id = UUID.randomUUID(),
        title = title,
        mediaKind = "audio",
        mediaFilename = "media.mp3",
        transcriptFilename = "text.srt",
        duration = 60.0,
        sourceLanguageCode = language,
        resourceRevision = "r1",
    )

    fun entry(text: String, item: LearningItemEntity, context: String? = null): DictionaryEntryEntity {
        val location = context?.indexOf(text)?.takeIf { it >= 0 }
        return DictionaryEntryRecord.new(
            text = text,
            sourceItemID = item.id,
            sourceTitle = item.title,
            sourceLanguageCode = item.sourceLanguageCode,
            contextText = context,
            contextSelectionLocation = location,
            contextSelectionLength = location?.let { text.length },
        ).toEntity()
    }
}
