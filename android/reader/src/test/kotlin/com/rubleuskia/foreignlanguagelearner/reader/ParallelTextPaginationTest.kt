package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pages of whole sentence blocks with a measurer that wraps at a fixed number of characters per line: the pages
 * cover the text, every block fits with its translation, and no sentence straddles a page.
 */
class ParallelTextPaginationTest {
    /** `lines × lineHeight`, wrapping at `width` characters; translations are 80 % as tall. */
    private class FakeParagraphMeasurer(private val width: Int, private val lineHeight: Int) : ParagraphMeasurer {
        override fun heights(paragraphs: List<String>, translation: Boolean, widthPx: Int): IntArray {
            val height = if (translation) lineHeight * 4 / 5 else lineHeight
            return IntArray(paragraphs.size) { index ->
                val length = paragraphs[index].length
                maxOf(1, (length + width - 1) / width) * height
            }
        }
    }

    private val text = (0 until SENTENCES).joinToString(" ") { "Zdanie numer $it ma kilka słów w środku." }
    private val reader = ReaderText(text)
    private val metrics = ParallelTextMetrics(
        widthPx = 400,
        blockSpacingPx = 10,
        translationSpacingPx = 2,
        columnGapPx = 16,
    )
    private val measurer = FakeParagraphMeasurer(width = 24, lineHeight = 30)

    private fun translations(every: Int = 2): List<TranslatedSentence> =
        ParallelTextLayout.blockRanges(reader).filterIndexed { index, _ -> index % every == 0 }.map {
            TranslatedSentence(it, "Перевод предложения, который занимает заметно больше места.")
        }

    @Test
    fun blocksCarryTheirTranslationsAndMeasuredHeights() {
        val plan = ParallelTextLayout.plan(ParallelTextMode.UNDER, reader, translations(), metrics, measurer)
        val ranges = ParallelTextLayout.blockRanges(reader)
        assertEquals(ranges, plan.blocks.map { it.range })
        val first = plan.blocks[0]
        assertEquals("Перевод предложения, который занимает заметно больше места.", first.translation)
        // "Zdanie numer 0 ma kilka słów w środku." is 38 characters: two lines; the translation 59: three lines of 24.
        assertEquals(60 + 2 + 72, first.heightPx)
        assertEquals(72, first.translationHeightPx)
        assertNull(plan.blocks[1].translation)
        assertEquals(60, plan.blocks[1].heightPx)
        assertEquals(0, plan.blocks[1].translationHeightPx)
    }

    @Test
    fun columnsTakeTheTallerOfTextAndTranslation() {
        val plan = ParallelTextLayout.plan(ParallelTextMode.COLUMNS, reader, translations(), metrics, measurer)
        assertEquals(220, metrics.leftWidthPx)
        assertEquals(164, metrics.rightWidthPx)
        assertEquals(maxOf(60, 72), plan.blocks[0].heightPx)
        assertEquals(60, plan.blocks[1].heightPx)
    }

    @Test
    fun pagesCoverTheTextFitTheirBlocksAndNeverSplitASentence() {
        val plan = ParallelTextLayout.plan(ParallelTextMode.UNDER, reader, translations(), metrics, measurer)
        val pageHeight = 300
        val pages = ParallelTextPagination.ranges(text.length, plan.blocks, metrics.blockSpacingPx, pageHeight)
        assertTrue(pages.size > 1)
        assertEquals(text, pages.joinToString("") { it.substring(text) })
        for (block in plan.blocks) {
            val owners = pages.filter { it.intersects(block.range) }
            assertEquals("A sentence has one page: ${block.range}", 1, owners.size)
            assertEquals(block.range, block.range.intersection(owners.single()))
        }
        for (page in pages) {
            val blocks = plan.blocksIn(page)
            val used = blocks.sumOf { it.heightPx } + metrics.blockSpacingPx * (blocks.size - 1)
            assertTrue("Page $page uses $used of $pageHeight", used <= pageHeight || blocks.size == 1)
        }
        // A page that fits two blocks does not leave a third that would have fit.
        val reserved = pages.windowed(2).map { (page, next) ->
            val blocks = plan.blocksIn(page)
            val used = blocks.sumOf { it.heightPx } + metrics.blockSpacingPx * (blocks.size - 1)
            used + metrics.blockSpacingPx + plan.blocksIn(next).first().heightPx > pageHeight
        }
        assertTrue(reserved.all { it })
    }

    @Test
    fun anOversizedBlockGetsItsOwnPage() {
        val plan = ParallelTextLayout.plan(ParallelTextMode.UNDER, reader, translations(every = 1), metrics, measurer)
        val pages = ParallelTextPagination.ranges(text.length, plan.blocks, metrics.blockSpacingPx, pageHeightPx = 50)
        assertEquals(plan.blocks.size, pages.size)
        assertEquals(Utf16Range(0, plan.blocks[1].range.location), pages[0])
    }

    /** R2-PAR-09 in the parallel text modes: a short first sentence shares the page of the oversized one after it. */
    @Test
    fun aShortLeadInStaysOnThePageOfTheOversizedBlockAfterIt() {
        fun block(start: Int, height: Int) = ParallelTextBlock(Utf16Range(start, 10), null, 0, height)
        val pages = ParallelTextPagination.ranges(
            textLength = 40,
            blocks = listOf(block(0, 40), block(10, 500), block(20, 200), block(30, 500)),
            blockSpacingPx = 10,
            pageHeightPx = 300,
        )
        assertEquals(listOf(Utf16Range(0, 20), Utf16Range(20, 10), Utf16Range(30, 10)), pages)
    }

    @Test
    fun emptyAndSentencelessTextsStillPaginate() {
        assertEquals(emptyList<Utf16Range>(), ParallelTextPagination.ranges(0, emptyList(), 10, 300))
        assertEquals(listOf(Utf16Range(0, 5)), ParallelTextPagination.ranges(5, emptyList(), 10, 300))
    }

    private companion object {
        const val SENTENCES = 12
    }
}
