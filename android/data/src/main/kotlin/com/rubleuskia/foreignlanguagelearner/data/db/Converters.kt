package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.TypeConverter
import com.rubleuskia.foreignlanguagelearner.core.dictionary.WordHelpItem
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

/**
 * JSON columns for the embedded value lists; UUIDs in the uppercase iOS form; instants as epoch milliseconds.
 * A date from a file is already a whole millisecond (`roundedToMilliseconds`); only the clock is truncated here.
 */
class Converters {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @TypeConverter fun uuidToString(value: UUID?): String? = value?.iosString()

    @TypeConverter fun stringToUuid(value: String?): UUID? = value?.let(UUID::fromString)

    @TypeConverter fun instantToLong(value: Instant?): Long? = value?.toEpochMilli()

    @TypeConverter fun longToInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)

    @TypeConverter fun segmentsToJson(value: List<TranscriptSegment>): String =
        json.encodeToString(ListSerializer(TranscriptSegment.serializer()), value)

    @TypeConverter fun jsonToSegments(value: String): List<TranscriptSegment> =
        json.decodeFromString(ListSerializer(TranscriptSegment.serializer()), value)

    @TypeConverter fun partsToJson(value: List<LearningPart>): String =
        json.encodeToString(ListSerializer(LearningPart.serializer()), value)

    @TypeConverter fun jsonToParts(value: String): List<LearningPart> =
        json.decodeFromString(ListSerializer(LearningPart.serializer()), value)

    @TypeConverter fun tracksToJson(value: List<LearningTrack>): String =
        json.encodeToString(ListSerializer(LearningTrack.serializer()), value)

    @TypeConverter fun jsonToTracks(value: String): List<LearningTrack> =
        json.decodeFromString(ListSerializer(LearningTrack.serializer()), value)

    @TypeConverter fun wordHelpToJson(value: List<WordHelpItem>): String =
        json.encodeToString(ListSerializer(WordHelpItem.serializer()), value)

    @TypeConverter fun jsonToWordHelp(value: String): List<WordHelpItem> =
        json.decodeFromString(ListSerializer(WordHelpItem.serializer()), value)
}
