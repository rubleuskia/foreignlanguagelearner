package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Inline legacy text or an imported file whose words count towards a book's vocabulary. */
data class ReadingTextSource(val text: String?, val file: File?, val fileExtension: String) {
    fun load(): String {
        text?.let { return it }
        val file = file ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
        if (!file.isFile) throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
        return TranscriptParser.parse(file.readText(Charsets.UTF_8), fileExtension).text
    }

    /** Imported files are immutable: identity, size and timestamps invalidate the cache; inline text is content-addressed. */
    fun cacheKey(tokenizerVersion: Int = VocabularyTokenizer.VERSION): String {
        text?.let { return sha256Hex("parser1:tokenizer$tokenizerVersion:$fileExtension:$it") }
        val file = file ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
        if (!file.isFile) throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        val stamp = listOf(
            file.path,
            fileExtension,
            attributes.size().toString(),
            attributes.lastModifiedTime().toMillis().toString(),
            attributes.creationTime().toMillis().toString(),
            attributes.fileKey()?.toString() ?: "",
        ).joinToString("|")
        return sha256Hex("parser1:tokenizer$tokenizerVersion:$stamp")
    }
}

sealed class ReadingScope {
    data object Book : ReadingScope()
    data class Track(val id: String) : ReadingScope()
    data class Part(val id: UUID) : ReadingScope()
}

data class ReadingCompletionProposal(
    val itemID: UUID,
    val language: String,
    val scope: ReadingScope,
    val words: Set<String>,
    val fingerprint: String,
    val added: Int,
    val hasText: Boolean,
) {
    val isBook: Boolean get() = scope == ReadingScope.Book
}

/** Which texts a completion of a book, track or part covers; `ReadingCompletionService.sources` on iOS. */
object ReadingCompletionService {
    fun sources(item: LearningItemEntity, directory: File, scope: ReadingScope): List<ReadingTextSource> {
        fun trackSource(track: LearningTrack): ReadingTextSource? {
            val filename = track.subtitleFilename ?: return null
            return ReadingTextSource(null, File(directory, filename), filename.substringAfterLast('.', ""))
        }
        return when (scope) {
            ReadingScope.Book -> if (item.tracks.isEmpty()) {
                listOf(ReadingTextSource(TranscriptDocument(item.segments).text, null, "txt"))
            } else {
                val full = if (item.transcriptFilename.isEmpty()) {
                    emptyList()
                } else {
                    listOf(ReadingTextSource(null, File(directory, item.transcriptFilename), "txt"))
                }
                full + item.tracks.mapNotNull(::trackSource)
            }
            is ReadingScope.Track -> {
                val track = item.tracks.firstOrNull {
                    it.id == scope.id
                } ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
                listOfNotNull(trackSource(track))
            }
            is ReadingScope.Part -> {
                val part = item.parts.firstOrNull {
                    it.id == scope.id
                } ?: throw ReadingVocabularyException(ReadingVocabularyError.MISSING_ITEM)
                val segments = item.segments.filter {
                    (it.end ?: Double.NEGATIVE_INFINITY) > part.start && (it.start ?: Double.POSITIVE_INFINITY) < part.end
                }
                listOf(ReadingTextSource(TranscriptDocument(segments).text, null, "txt"))
            }
        }
    }

    fun completed(item: LearningItemEntity, scope: ReadingScope): Boolean = when (scope) {
        ReadingScope.Book -> item.isBookCompleted
        is ReadingScope.Track -> item.tracks.firstOrNull { it.id == scope.id }?.isCompleted == true
        is ReadingScope.Part -> item.parts.firstOrNull { it.id == scope.id }?.isCompleted == true
    }
}
