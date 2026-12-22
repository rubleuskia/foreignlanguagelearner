package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import android.database.sqlite.SQLiteDatabase
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.model.iosString
import com.rubleuskia.foreignlanguagelearner.data.model.uuidOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class BookVocabularySummary(val total: Int, val new: Int)

/**
 * Disposable projection of known words over the library's texts in `VocabularyIndex/index-v1.sqlite`.
 * Room owns knowledge; startup reconciles it before counts are published. The schema is the iOS one.
 */
class VocabularyIndex(
    private val file: File?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()
    private var database: SQLiteDatabase? = null

    @Volatile var tokenizedSources: Int = 0
        private set

    @Volatile var visitedPostings: Int = 0
        private set

    private fun db(): SQLiteDatabase {
        database?.let { return it }
        val db = if (file == null) {
            SQLiteDatabase.create(null)
        } else {
            file.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(file, null)
        }
        if (file != null) db.enableWriteAheadLogging()
        for (statement in SCHEMA) db.execSQL(statement)
        database = db
        return db
    }

    private suspend fun <T> locked(block: suspend () -> T): T = lock.withLock { withContext(dispatcher) { block() } }

    suspend fun reset() = locked {
        database?.close()
        database = null
        val file = file ?: return@locked
        for (path in listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal"))) {
            if (path.exists()) path.delete()
        }
    }

    suspend fun reconcile(knowledge: Map<String, Set<String>>): Map<UUID, BookVocabularySummary> = locked {
        val db = db()
        db.transaction {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS snapshot(word_id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM snapshot")
            for ((language, forms) in knowledge) {
                for (form in forms) {
                    coroutineContext.ensureActive()
                    db.execSQL("INSERT OR IGNORE INTO snapshot VALUES (?)", arrayOf(db.word(language, form)))
                }
            }
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS delta(word_id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM delta")
            db.execSQL("INSERT INTO delta SELECT word_id FROM known EXCEPT SELECT word_id FROM snapshot")
            adjustCounts(db, 1)
            db.execSQL("DELETE FROM known WHERE word_id IN (SELECT word_id FROM delta)")
            db.execSQL("DELETE FROM delta")
            db.execSQL("INSERT INTO delta SELECT word_id FROM snapshot EXCEPT SELECT word_id FROM known")
            adjustCounts(db, -1)
            db.execSQL("INSERT OR IGNORE INTO known SELECT word_id FROM delta")
        }
        summariesOf(db)
    }

    suspend fun learn(forms: Set<String>, language: String): Map<UUID, BookVocabularySummary> = locked {
        val db = db()
        var affected: List<String> = emptyList()
        db.transaction {
            db.execSQL("CREATE TEMP TABLE IF NOT EXISTS delta(word_id INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM delta")
            for (form in forms) {
                coroutineContext.ensureActive()
                val id = db.word(language, form)
                db.execSQL(
                    "INSERT OR IGNORE INTO delta SELECT ? WHERE NOT EXISTS (SELECT 1 FROM known WHERE word_id=?)",
                    arrayOf(id, id),
                )
            }
            affected = adjustCounts(db, -1)
            db.execSQL("INSERT OR IGNORE INTO known SELECT word_id FROM delta")
        }
        buildMap {
            for (id in affected) {
                val uuid = uuidOrNull(id) ?: continue
                summaryOf(db, id)?.let { put(uuid, it) }
            }
        }
    }

    private fun adjustCounts(db: SQLiteDatabase, direction: Int): List<String> {
        val counts = db.rows(
            "SELECT bw.book_id, COUNT(*) FROM delta d CROSS JOIN book_word bw INDEXED BY book_word_by_word " +
                "ON bw.word_id=d.word_id GROUP BY bw.book_id",
        )
        for (row in counts) {
            val count = row[1].toInt()
            visitedPostings += count
            db.execSQL(
                "UPDATE book SET new_count=new_count+? WHERE id=?",
                arrayOf((direction * count).toLong(), row[0]),
            )
        }
        return counts.map { it[0] }
    }

    data class Analysis(val words: Set<String>, val fingerprint: String)

    suspend fun analyze(sources: List<ReadingTextSource>, language: String): Analysis = locked {
        analyzeLocked(
            sources,
            language,
        )
    }

    private suspend fun analyzeLocked(
        sources: List<ReadingTextSource>,
        @Suppress(
            "UNUSED_PARAMETER",
        ) language: String,
    ): Analysis {
        val db = db()
        val words = LinkedHashSet<String>()
        val fingerprints = mutableListOf<String>()
        for (source in sources) {
            coroutineContext.ensureActive()
            val key = source.cacheKey(VocabularyTokenizer.VERSION)
            fingerprints += key
            if (db.rows("SELECT id FROM source WHERE id=?", arrayOf(key)).isEmpty()) {
                val text = source.load()
                val forms = VocabularyTokenizer.forms(text)
                // A file changed while being read: never cache it under its previous revision.
                if (source.cacheKey(VocabularyTokenizer.VERSION) != key) {
                    throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
                }
                db.transaction {
                    db.execSQL("INSERT INTO source(id) VALUES (?)", arrayOf(key))
                    for (form in forms) {
                        coroutineContext.ensureActive()
                        db.execSQL("INSERT INTO source_form(source_id,form) VALUES (?,?)", arrayOf(key, form))
                    }
                }
                tokenizedSources += 1
            }
            for (row in db.rows("SELECT form FROM source_form WHERE source_id=?", arrayOf(key))) words += row[0]
        }
        return Analysis(words, digest(fingerprints.joinToString(":")))
    }

    suspend fun indexBook(id: UUID, language: String, sources: List<ReadingTextSource>): BookVocabularySummary = locked {
        val db = db()
        val bookID = id.iosString()
        val keys = sources.map { it.cacheKey(VocabularyTokenizer.VERSION) }
        val fingerprint = digest(keys.joinToString(":"))
        val previous = db.rows("SELECT revision,language FROM book WHERE id=?", arrayOf(bookID)).firstOrNull()
        if (previous == listOf(fingerprint, language)) summaryOf(db, bookID)?.let { return@locked it }
        val result = analyzeLocked(sources, language)
        coroutineContext.ensureActive()
        db.transaction {
            db.execSQL("DELETE FROM book_word WHERE book_id=?", arrayOf(bookID))
            db.execSQL("DELETE FROM book_source WHERE book_id=?", arrayOf(bookID))
            db.execSQL(
                "INSERT OR REPLACE INTO book(id,language,revision,total_count,new_count) VALUES (?,?,?,0,0)",
                arrayOf(bookID, language, result.fingerprint),
            )
            for (key in keys) db.execSQL("INSERT OR IGNORE INTO book_source VALUES (?,?)", arrayOf(bookID, key))
            for (form in result.words) {
                coroutineContext.ensureActive()
                db.execSQL("INSERT INTO book_word VALUES (?,?)", arrayOf(bookID, db.word(language, form)))
            }
            db.execSQL(
                "UPDATE book SET total_count=?,new_count=(SELECT COUNT(*) FROM book_word bw LEFT JOIN known k ON k.word_id=bw.word_id " +
                    "WHERE bw.book_id=book.id AND k.word_id IS NULL) WHERE id=?",
                arrayOf(result.words.size.toLong(), bookID),
            )
        }
        summaryOf(db, bookID) ?: error("Book summary missing after indexing")
    }

    suspend fun retainBooks(ids: Set<UUID>) = locked {
        val db = db()
        val keep = ids.mapTo(HashSet()) { it.iosString() }
        db.transaction {
            for (row in db.rows("SELECT id FROM book")) {
                if (row[0] in keep) continue
                db.execSQL("DELETE FROM book_word WHERE book_id=?", arrayOf(row[0]))
                db.execSQL("DELETE FROM book_source WHERE book_id=?", arrayOf(row[0]))
                db.execSQL("DELETE FROM book WHERE id=?", arrayOf(row[0]))
            }
            db.execSQL("DELETE FROM source_form WHERE source_id NOT IN (SELECT source_id FROM book_source)")
            db.execSQL("DELETE FROM source WHERE id NOT IN (SELECT source_id FROM book_source)")
            db.execSQL(
                "DELETE FROM word WHERE id NOT IN (SELECT word_id FROM known) AND id NOT IN (SELECT word_id FROM book_word)",
            )
        }
    }

    suspend fun summaries(): Map<UUID, BookVocabularySummary> = locked { summariesOf(db()) }

    private fun summariesOf(db: SQLiteDatabase): Map<UUID, BookVocabularySummary> = buildMap {
        for (row in db.rows("SELECT id,total_count,new_count FROM book")) {
            uuidOrNull(row[0])?.let { put(it, BookVocabularySummary(row[1].toInt(), row[2].toInt())) }
        }
    }

    private fun summaryOf(db: SQLiteDatabase, id: String): BookVocabularySummary? =
        db.rows("SELECT total_count,new_count FROM book WHERE id=?", arrayOf(id)).firstOrNull()
            ?.let { BookVocabularySummary(it[0].toInt(), it[1].toInt()) }

    private fun SQLiteDatabase.word(language: String, form: String): Long {
        val canonical = SourceLanguage.canonical(language)
        execSQL("INSERT OR IGNORE INTO word(language,form) VALUES (?,?)", arrayOf(canonical, form))
        return rows("SELECT id FROM word WHERE language=? AND form=?", arrayOf(canonical, form))[0][0].toLong()
    }

    private fun SQLiteDatabase.rows(sql: String, args: Array<String> = emptyArray()): List<List<String>> =
        rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) ?: "" })
            }
        }

    private inline fun SQLiteDatabase.transaction(body: () -> Unit) {
        beginTransactionNonExclusive()
        try {
            body()
            setTransactionSuccessful()
        } finally {
            endTransaction()
        }
    }

    companion object {
        const val FILE_NAME = "index-v1.sqlite"

        fun digest(text: String): String = sha256Hex(text)

        private val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS word(id INTEGER PRIMARY KEY, language TEXT NOT NULL, form TEXT NOT NULL, " +
                "UNIQUE(language,form))",
            "CREATE TABLE IF NOT EXISTS known(word_id INTEGER PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS source(id TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS source_form(source_id TEXT NOT NULL, form TEXT NOT NULL, " +
                "PRIMARY KEY(source_id,form)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS book(id TEXT PRIMARY KEY,language TEXT NOT NULL,revision TEXT NOT NULL," +
                "total_count INTEGER NOT NULL,new_count INTEGER NOT NULL CHECK(new_count>=0 AND new_count<=total_count))",
            "CREATE TABLE IF NOT EXISTS book_word(book_id TEXT NOT NULL,word_id INTEGER NOT NULL," +
                "PRIMARY KEY(book_id,word_id)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS book_word_by_word ON book_word(word_id,book_id)",
            "CREATE TABLE IF NOT EXISTS book_source(book_id TEXT NOT NULL,source_id TEXT NOT NULL," +
                "PRIMARY KEY(book_id,source_id)) WITHOUT ROWID",
        )
    }
}
