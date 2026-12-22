package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicTranscriptParser
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.BasicVocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.TranscriptParsing
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyTokenizing
import java.io.File

/** The word forms of a text about to be imported and a fingerprint of the text itself. */
data class VocabularyImportPreview(val words: Set<String>, val fingerprint: String) {
    companion object {
        fun combined(previews: List<VocabularyImportPreview>): VocabularyImportPreview = VocabularyImportPreview(
            words = previews.flatMapTo(LinkedHashSet()) { it.words },
            fingerprint = VocabularyIndex.digest(previews.map { it.fingerprint }.sorted().joinToString(":")),
        )

        fun of(text: String, tokenizer: VocabularyTokenizing = BasicVocabularyTokenizer): VocabularyImportPreview =
            VocabularyImportPreview(tokenizer.forms(text), sha256Hex(text))

        @Throws(BookImportException::class)
        fun file(
            file: File,
            fileExtension: String = file.extension,
            limit: Int = BookImportLimits.standard.maximumTranscriptBytes,
            parser: TranscriptParsing = BasicTranscriptParser,
            tokenizer: VocabularyTokenizing = BasicVocabularyTokenizer,
        ): VocabularyImportPreview {
            val size = file.length()
            if (!file.isFile || size <= 0 || size > limit) {
                throw BookImportException("Transcript must be nonempty and smaller than 10 MB.")
            }
            val bytes = file.readBytes()
            val text = bytes.takeIf { it.size <= limit }?.let(BookManifestValidator::utf8OrNull)
                ?: throw BookImportException("Choose a UTF-8 transcript under 10 MB.")
            return of(parser.parse(text, fileExtension).text, tokenizer)
        }
    }
}
