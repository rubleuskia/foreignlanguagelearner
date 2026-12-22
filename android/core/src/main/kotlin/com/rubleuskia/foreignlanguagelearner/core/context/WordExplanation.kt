package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

@Serializable
data class WordExplanation(val definition: String, val meaningInContext: String, val examples: List<Example>) {
    @Serializable
    data class Example(val phrase: String, val translation: String)

    fun validated(): WordExplanation {
        fun valid(
            text: String,
            limit: Int,
        ): Boolean = SwiftText.trimWhitespaceAndNewlines(text).isNotEmpty() && text.length <= limit
        val ok = valid(definition, MAXIMUM_DEFINITION) && valid(meaningInContext, MAXIMUM_MEANING) &&
            examples.size in MINIMUM_EXAMPLES..MAXIMUM_EXAMPLES &&
            examples.all { valid(it.phrase, MAXIMUM_PHRASE) && valid(it.translation, MAXIMUM_TRANSLATION) }
        if (!ok) throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        return this
    }

    companion object {
        private const val MAXIMUM_DEFINITION = 1_200
        private const val MAXIMUM_MEANING = 700
        private const val MAXIMUM_PHRASE = 300
        private const val MAXIMUM_TRANSLATION = 400
        private const val MINIMUM_EXAMPLES = 1
        private const val MAXIMUM_EXAMPLES = 2
    }
}

@Serializable
data class WordExplanationInput(
    val sourceWord: String,
    val lemma: String,
    val context: String,
    val selectionLocationUTF16: Int,
    val selectionLengthUTF16: Int,
    val sourceLanguage: String,
    val targetLanguage: String,
)

@Serializable
data class WordExplanationRecord(val key: String, val value: WordExplanation)

/** The on-disk cache of explanations (`WordExplanations-v1.json`): the pure file half of the iOS cache actor. */
object WordExplanationRecords {
    const val FILE_NAME = "WordExplanations-v1.json"
    const val MAXIMUM_RECORDS = 200

    /** The server chooses the model and prompt, so explanations depend on the server contract version. */
    const val VERSION = "word-explanation-v4"

    private val listSerializer = ListSerializer(WordExplanationRecord.serializer())

    fun key(input: WordExplanationInput): String {
        val json = SwiftJson.encode(
            WordExplanationInput.serializer(),
            input,
            SwiftJson.Format(prettyPrinted = false, sortedKeys = true),
        )
        return Sha256.hex(json + "|" + VERSION)
    }

    /** The last 200 valid records of the file, or nothing when there is no file. Unreadable files throw. */
    fun backupRecords(file: File?): List<WordExplanationRecord> {
        if (file == null || !file.isFile) return emptyList()
        return decode(file.readBytes())
    }

    /** The last 200 valid records of a cache file's bytes, in any key order iOS or Android wrote them. */
    fun decode(bytes: ByteArray): List<WordExplanationRecord> =
        SwiftJson.decode(listSerializer, bytes).takeLast(MAXIMUM_RECORDS).filter {
            runCatching { it.value.validated() }.isSuccess
        }

    fun restoreRecords(records: List<WordExplanationRecord>, file: File?) {
        if (file == null) return
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeBytes(encode(records))
        if (!temporary.renameTo(file)) {
            file.writeBytes(temporary.readBytes())
            temporary.delete()
        }
    }

    fun encode(records: List<WordExplanationRecord>): ByteArray = SwiftJson.encodeToBytes(
        listSerializer,
        records,
        SwiftJson.Format.compact,
    )

    /** `store`: replaces the record for `key` and keeps the newest 200. */
    fun storing(
        records: List<WordExplanationRecord>,
        value: WordExplanation,
        key: String,
    ): List<WordExplanationRecord> =
        (records.filter { it.key != key } + WordExplanationRecord(key, value.validated())).takeLast(MAXIMUM_RECORDS)
}
