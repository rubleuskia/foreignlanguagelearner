package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class VocabularyIndexTest {
    @get:Rule val folder = TemporaryFolder()

    private fun source(text: String) = ReadingTextSource(text, null, "txt")

    private fun uniqueForm(number: Int): String {
        var value = number
        val letters = StringBuilder()
        do {
            letters.append('a' + value % 26)
            value /= 26
        } while (value > 0)
        return "word$letters"
    }

    @Test fun postingsUpdateOnlyMatchingBooksAndAreIdempotent() = runTest {
        val index = VocabularyIndex(null)
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        index.reconcile(mapOf("pl" to setOf("kot")))
        val first = index.indexBook(a, "pl", listOf(source("kot dom dom")))
        val second = index.indexBook(b, "pl", listOf(source("dom pies")))
        index.indexBook(UUID.randomUUID(), "en", listOf(source("dom")))
        index.indexBook(UUID.randomUUID(), "pl", listOf(source("koń")))
        assertEquals(BookVocabularySummary(2, 1), first)
        assertEquals(2, second.new)
        val changed = index.learn(setOf("dom"), "pl")
        assertEquals(setOf(a, b), changed.keys)
        assertEquals(0, changed[a]?.new)
        assertEquals(1, changed[b]?.new)
        val visits = index.visitedPostings
        assertEquals(2, visits)
        assertTrue(index.learn(setOf("dom"), "pl").isEmpty())
        assertEquals(visits, index.visitedPostings)
    }

    @Test fun persistentSourceCacheReconcilesAfterMissedKnowledgeUpdate() = runTest {
        val file = File(folder.newFolder(), "index.sqlite")
        val id = UUID.randomUUID()
        val original = VocabularyIndex(file)
        original.reconcile(emptyMap())
        original.indexBook(id, "pl", listOf(source("kot pies")))
        val reopened = VocabularyIndex(file)
        val recovered = reopened.reconcile(mapOf("pl" to setOf("kot")))
        assertEquals(1, recovered[id]?.new)
        val warm = reopened.indexBook(id, "pl", listOf(source("kot pies")))
        assertEquals(1, warm.new)
        assertEquals(0, reopened.tokenizedSources)
        reopened.retainBooks(emptySet())
        assertTrue(reopened.summaries().isEmpty())
        assertEquals(0, reopened.indexBook(UUID.randomUUID(), "pl", listOf(source("kot"))).new)
    }

    @Test fun sourceChangesAndMissingFilesNeverPublishPartialCounts() = runTest {
        val file = folder.newFile("text.txt")
        file.writeText("kot")
        val index = VocabularyIndex(null)
        val id = UUID.randomUUID()
        val sources = listOf(ReadingTextSource(null, file, "txt"))
        assertEquals(1, index.indexBook(id, "pl", sources).total)
        Thread.sleep(5)
        file.writeText("kot pies i mysz")
        assertEquals(4, index.indexBook(id, "pl", sources).total)
        file.delete()
        val failed = runCatching { index.indexBook(id, "pl", sources) }
        assertTrue(failed.isFailure)
        assertEquals(4, index.summaries()[id]?.total)
    }

    @Test fun randomizedMembershipMatchesSetReference() = runTest {
        val index = VocabularyIndex(null)
        val books = HashMap<UUID, Set<String>>()
        val known = HashSet<String>()
        for (book in 0 until 10) {
            val words = (0 until 200).filter { (it + book) % 7 == 0 || it % 17 == 0 }.mapTo(HashSet(), ::uniqueForm)
            val id = UUID.randomUUID()
            books[id] = words
            index.indexBook(id, "pl", listOf(source(words.joinToString(" "))))
        }
        for (step in 0 until 6) {
            val delta = (0 until 200).filter { (it + step) % 13 == 0 }.mapTo(HashSet(), ::uniqueForm)
            known += delta
            index.learn(delta, "pl")
            val summaries = index.summaries()
            for ((id, words) in books) assertEquals(
                BookVocabularySummary(words.size, (words - known).size),
                summaries[id],
            )
        }
    }

    @Test fun resetRebuildsFromScratch() = runTest {
        val index = VocabularyIndex(File(folder.newFolder(), "index.sqlite"))
        val common = (0 until 50).mapTo(HashSet(), ::uniqueForm)
        val id = UUID.randomUUID()
        index.indexBook(id, "pl", listOf(source((common + "extra").joinToString(" "))))
        index.learn(common, "pl")
        index.reset()
        index.reconcile(mapOf("pl" to common))
        assertEquals(
            BookVocabularySummary(51, 1),
            index.indexBook(id, "pl", listOf(source((common + "extra").joinToString(" ")))),
        )
    }
}
