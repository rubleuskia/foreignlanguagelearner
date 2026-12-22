package com.rubleuskia.foreignlanguagelearner.reader

import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderModelsTest {
    @Test
    fun followKeepsTheLineInsideTheReadingZoneAndScrollsItToFortyPercent() {
        // A 1000 px viewport over 5000 px of content; the line sits at 450 px of the viewport: inside 35–60 %.
        assertNull(TranscriptFollowLayout.followOffsetY(2_440f, 2_460f, 2_000f, 1_000f, 5_000f, force = false))
        // The same line below the zone is brought to 40 % of the viewport.
        val target = TranscriptFollowLayout.followOffsetY(2_440f, 2_460f, 1_000f, 1_000f, 5_000f, force = false)
        assertEquals(2_050f, target)
        // Forced moves ignore the zone; the offset is clamped to the content.
        assertEquals(2_050f, TranscriptFollowLayout.followOffsetY(2_440f, 2_460f, 2_000f, 1_000f, 5_000f, force = true))
        assertEquals(4_000f, TranscriptFollowLayout.followOffsetY(4_990f, 5_000f, 0f, 1_000f, 5_000f, force = true))
        assertEquals(0f, TranscriptFollowLayout.followOffsetY(10f, 30f, 500f, 1_000f, 5_000f, force = true))
        assertNull(
            TranscriptFollowLayout.followOffsetY(
                10f,
                30f,
                0f,
                100f,
                500f,
                topInset = 60f,
                bottomInset = 50f,
                force = true,
            ),
        )
    }

    @Test
    fun newWordsInsideTranslatedSentencesGetAccentMarks() {
        val unknown = listOf(Utf16Range(2, 3), Utf16Range(12, 4), Utf16Range(30, 2), Utf16Range(45, 3))
        val translated = listOf(Utf16Range(28, 10), Utf16Range(10, 8))
        assertEquals(
            listOf(Utf16Range(12, 4), Utf16Range(30, 2)),
            ReaderDecorationModel.translatedWordRanges(unknown, translated),
        )
        assertEquals(emptyList<Utf16Range>(), ReaderDecorationModel.translatedWordRanges(unknown, emptyList()))
    }

    @Test
    fun fontScaleStepsStayWithinTheRange() {
        assertEquals(0.875, ReaderFontScale.smaller(1.0), 0.0)
        assertEquals(0.75, ReaderFontScale.smaller(0.8), 0.0)
        assertEquals(1.75, ReaderFontScale.larger(1.7), 0.0)
        assertEquals(1.125, ReaderFontScale.larger(1.0), 0.0)
        assertEquals(ReaderTextLayout.PAGES, ReaderTextLayout.from(null))
        assertEquals(ReaderTextLayout.VERTICAL, ReaderTextLayout.from("vertical"))
    }

    @Test
    fun chapterDurationsFormatLikeTheIOSPicker() {
        assertEquals("0:05", ChapterPickerSnapshot.formattedDuration(5.4))
        assertEquals("12:03", ChapterPickerSnapshot.formattedDuration(723.0))
        assertEquals("1:00:00", ChapterPickerSnapshot.formattedDuration(3_599.6))
        assertEquals("–", ChapterPickerSnapshot.formattedDuration(Double.NaN))
        assertEquals("–", ChapterPickerSnapshot.formattedDuration(-1.0))
    }

    @Test
    fun selectionModelClearsThroughAGenerationAndDropsTheToastOnANewSelection() {
        val model = ReaderSelectionModel()
        val selection = ReaderTextSelection("word", Utf16Range(0, 4), null, null)
        model.toast = ReaderSelectionModel.Toast(canUndo = true)
        model.update(selection)
        assertEquals(selection, model.selection)
        assertNull(model.toast)
        model.clear()
        assertNull(model.selection)
        assertEquals(1, model.clearGeneration)
        model.sheetRequest = ReaderSelectionModel.SheetRequest(selection)
        model.reset()
        assertNull(model.sheetRequest)
        assertEquals(2, model.clearGeneration)
    }
}
