package com.rubleuskia.foreignlanguagelearner.ui.importing

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** The review-step rules of `BookImportView`: track order of manifest packages, replacement confirmation. */
class ImportWizardUiStateTest {
    private val tracks = listOf(track("one"), track("two"))

    private fun track(id: String) = BookImportService.PreviewTrack(
        id = id,
        title = id,
        sourcePath = "$id.m4a",
        mediaFilename = "$id.m4a",
        subtitleFilename = null,
        duration = 10.0,
        alignmentStatus = TrackAlignmentStatus.UNTIMED,
    )

    private fun preview(manifest: Boolean) = BookImportService.Preview(
        id = UUID.randomUUID(),
        itemID = UUID.randomUUID(),
        title = "Book",
        sourceLanguage = "pl",
        tracks = tracks,
        transcriptCandidates = emptyList(),
        selectedTranscript = null,
        isManifestPackage = manifest,
        ignoredFileCount = 0,
    )

    private fun reviewing(manifest: Boolean) = ImportWizardUiState(
        step = WizardStep.REVIEW,
        preview = preview(manifest),
        title = "Book",
        orderedTracks = tracks,
    )

    @Test
    fun rawArchiveTracksCanBeReorderedAndAMoveClearsTheCommitError() {
        val state = reviewing(manifest = false).copy(error = "Track order contains missing or duplicate tracks.")
        assertTrue(state.canReorderTracks)
        assertFalse(state.canCommit)
        val moved = state.movingTrack(0, 1)
        assertEquals(listOf("two", "one"), moved.orderedTracks.map { it.id })
        assertNull(moved.error)
        assertTrue(moved.canCommit)
        assertSame(moved, moved.movingTrack(1, 1))
        assertSame(moved, moved.movingTrack(0, -1))
    }

    @Test
    fun manifestPackageTracksKeepTheirOrder() {
        val state = reviewing(manifest = true)
        assertFalse(state.canReorderTracks)
        assertSame(state, state.movingTrack(0, 1))
        assertFalse(reviewing(manifest = false).copy(orderedTracks = tracks.take(1)).canReorderTracks)
    }

    @Test
    fun replacingAsksForConfirmationOnlyWhenTheBookHasTheResource() {
        val textBook = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Text",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
        )
        val audioBook = textBook.copy(
            mediaKind = "audio",
            transcriptFilename = "",
            tracks = listOf(LearningTrack("t", "Chapter", "a.m4a", duration = 10.0)),
        )
        assertFalse(ImportWizardUiState().replacing)
        assertTrue(ImportWizardUiState(update = textBook, action = BookResourceAction.TEXT).replacing)
        assertFalse(ImportWizardUiState(update = textBook, action = BookResourceAction.AUDIO).replacing)
        assertTrue(ImportWizardUiState(update = audioBook, action = BookResourceAction.AUDIO).replacing)
        assertFalse(ImportWizardUiState(update = audioBook, action = BookResourceAction.TEXT).replacing)
        assertFalse(ImportWizardUiState(update = audioBook, action = BookResourceAction.SYNCHRONIZATION).replacing)
        val synchronized = audioBook.copy(tracks = audioBook.tracks.map { it.copy(subtitleFilename = "a.srt") })
        assertTrue(ImportWizardUiState(update = synchronized, action = BookResourceAction.SYNCHRONIZATION).replacing)
    }
}
