package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportLimits
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import java.io.File

/** The word forms of a text about to be imported and a fingerprint of the text itself. */
data class VocabularyImportPreview(val words: Set<String>, val fingerprint: String) {
    companion object {
        fun combined(previews: List<VocabularyImportPreview>): VocabularyImportPreview = VocabularyImportPreview(
            words = previews.flatMapTo(LinkedHashSet()) { it.words },
            fingerprint = VocabularyIndex.digest(previews.map { it.fingerprint }.sorted().joinToString(":")),
        )

        fun of(text: String): VocabularyImportPreview = VocabularyImportPreview(
            VocabularyTokenizer.forms(text),
            sha256Hex(text),
        )

        @Throws(BookImportException::class)
        fun file(
            file: File,
            fileExtension: String = file.extension,
            limit: Int = BookImportLimits.standard.maximumTranscriptBytes,
        ): VocabularyImportPreview {
            val size = file.length()
            if (!file.isFile || size <= 0 || size > limit) {
                throw BookImportException("Transcript must be nonempty and smaller than 10 MB.")
            }
            val bytes = file.readBytes()
            val text = bytes.takeIf { it.size <= limit }?.let(BookManifestValidator::decodeUtf8)
                ?: throw BookImportException("Choose a UTF-8 transcript under 10 MB.")
            return of(TranscriptParser.parse(text, fileExtension).text)
        }
    }
}
