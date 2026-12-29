package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentState
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.presentsError
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.premium.LibraryLimitSheet
import com.rubleuskia.foreignlanguagelearner.ui.premium.LocalPremiumTerms

private const val PROGRESS_TOTAL = 100f
private const val BYTES_PER_MB = 1_000_000.0
private val audioTypes = arrayOf("audio/*", "application/zip", "application/x-zip-compressed")
private val textTypes = arrayOf("text/plain", "application/epub+zip")

/** The cloud alignment wizard (`CloudAlignmentView`): files, upload, generate, the status and the request list. */
@Composable
fun CloudAlignmentScreen(navController: NavController, viewModel: CloudAlignmentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.startPolling()
        onStopOrDispose { viewModel.stopPolling() }
    }
    LaunchedEffect(state.result.imported) {
        val item = state.result.imported ?: return@LaunchedEffect
        viewModel.consumeImported()
        navController.navigate(Route.BookDetail(item.id.toString()))
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.select(uri, audio = true)
    }
    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.select(uri, audio = false)
    }
    var confirmingReset by remember { mutableStateOf(false) }
    var storage by rememberSaveable { mutableStateOf(false) }
    val alignment = state.alignment
    val openCatalogBook: (String) -> Unit = { navController.openPage(Route.CatalogBook(it)) }
    LibraryLimitSheet(alignment.limit ?: state.result.limit, onDismiss = viewModel::dismissLimit)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("alignment.screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.upload_matching_book_audio_and_text_to_create_synchronized))
        Footnote(stringResource(R.string.txt_or_epub_mp3_m4a_wav_or_audio_zip))
        // The hours are the server's number; unknown, the line is left out.
        LocalPremiumTerms.current.limits?.let {
            Footnote(stringResource(R.string.premium_synchronizes_up_to_d_hours_of_audio_a_month, it.alignmentHours))
        }
        FilesSection(
            alignment,
            viewModel.languages,
            onTitle = viewModel::setTitle,
            onLanguage = viewModel::setLanguage,
            onPickAudio = { if (viewModel.mayChooseFiles()) pickAudio.launch(audioTypes) },
            onPickText = { if (viewModel.mayChooseFiles()) pickText.launch(textTypes) },
        )
        UploadSection(alignment, onUpload = viewModel::upload, onOpenCatalogBook = openCatalogBook)
        GenerateSection(alignment, state.result, viewModel::start, viewModel::importResult, openCatalogBook)
        if (alignment.working) InlineProgress(localizedMessage(alignment.activity).orEmpty())
        AlignmentError(alignment, onRefresh = viewModel::refresh, onManageStorage = { storage = true })
        JobList(alignment.jobs) { navController.openPage(Route.CloudAlignmentJob(it)) }
        OutlinedButton(onClick = {
            confirmingReset = true
        }, enabled = !alignment.working, modifier = Modifier.testTag("alignment.reset")) {
            Text(stringResource(R.string.new_alignment))
        }
        Footnote(stringResource(R.string.you_can_close_the_app_during_processing_reopen_this_screen_8d7d44c2))
    }
    if (storage) CloudStorageSheet(onDismiss = { storage = false })
    if (confirmingReset) {
        ResetDialog(
            onConfirm = {
                confirmingReset = false
                viewModel.reset()
            },
            onDismiss = { confirmingReset = false },
        )
    }
}

/** Section 1: the title, the source language and the two files. Disabled once a request exists. */
@Composable
internal fun FilesSection(
    alignment: CloudAlignmentState,
    languages: List<String>,
    onTitle: (String) -> Unit,
    onLanguage: (String) -> Unit,
    onPickAudio: () -> Unit,
    onPickText: () -> Unit,
) {
    val context = LocalContext.current
    val draft = alignment.draft
    val enabled = !alignment.locked && !alignment.working
    SectionTitle(stringResource(R.string.n_1_choose_files))
    val titleField = rememberFieldText(draft.title, onTitle)
    OutlinedTextField(
        value = titleField.text,
        onValueChange = titleField::edit,
        label = { Text(Localize.text(context, "Book title")) },
        enabled = enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("alignment.title"),
    )
    Text(stringResource(R.string.source_language), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (code in languages) {
            FilterChip(
                selected = draft.language == code,
                onClick = { onLanguage(code) },
                enabled = enabled,
                label = { Text(languageName(code)) },
                modifier = Modifier.testTag("alignment.language.$code"),
            )
        }
    }
    OutlinedButton(
        onClick = onPickAudio,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("alignment.audio"),
    ) {
        Text(draft.audioName ?: stringResource(R.string.choose_audio_or_audio_zip))
    }
    OutlinedButton(
        onClick = onPickText,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("alignment.text"),
    ) {
        Text(draft.textName ?: stringResource(R.string.choose_txt_or_epub))
    }
    Footnote(stringResource(R.string.zip_tracks_are_joined_in_filename_order_1_2_10_use_matching))
}

/**
 * Section 2: the prepared ZIP and the upload, or the check mark once the artifacts are in. Audio that is a prepared
 * catalog book is not sent: the section leads to that book instead.
 */
@Composable
private fun UploadSection(alignment: CloudAlignmentState, onUpload: () -> Unit, onOpenCatalogBook: (String) -> Unit) {
    val draft = alignment.draft
    SectionTitle(stringResource(R.string.n_2_upload_artifacts))
    draft.packageBytes?.let { Text(stringResource(R.string.prepared_zip_1f_mb, it / BYTES_PER_MB)) }
    val job = draft.job
    if (draft.catalogBook != null) {
        CatalogBookNotice(draft.catalogBook.id, onOpenCatalogBook)
    } else if (job != null && job.state != CloudAlignmentStatus.AWAITING_UPLOAD) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.artifacts_uploaded), Modifier.padding(start = 8.dp))
        }
    } else {
        Footnote(
            stringResource(R.string.your_audio_and_text_are_sent_to_our_server_to_be_76520de3),
            Modifier.testTag("alignment.notice"),
        )
        Button(
            onClick = onUpload,
            enabled = alignment.canUpload && !alignment.working,
            modifier = Modifier.testTag("alignment.upload"),
        ) {
            Text(stringResource(R.string.upload_artifacts))
        }
    }
}

/** Section 3: "Generate alignment" once uploaded, then the status of the request. */
@Composable
private fun GenerateSection(
    alignment: CloudAlignmentState,
    result: ResultImport,
    onStart: () -> Unit,
    onImport: (CloudAlignmentJob) -> Unit,
    onOpenCatalogBook: (String) -> Unit,
) {
    SectionTitle(stringResource(R.string.n_3_generate_alignment))
    val job = alignment.draft.job
    when {
        job == null -> Text(
            stringResource(R.string.upload_both_artifacts_first),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        job.isCatalogBook -> CatalogBookNotice(job.catalogBookId, onOpenCatalogBook)
        job.state == CloudAlignmentStatus.UPLOADED -> Button(
            onClick = onStart,
            enabled = !alignment.working,
            modifier = Modifier.testTag("alignment.generate"),
        ) { Text(stringResource(R.string.generate_alignment)) }
        job.state != CloudAlignmentStatus.AWAITING_UPLOAD -> CloudAlignmentStatusView(
            job,
            result,
            onImport = { onImport(job) },
        )
    }
}

@Composable
private fun JobList(jobs: List<CloudAlignmentJob>, onOpen: (String) -> Unit) {
    if (jobs.isEmpty()) return
    SectionTitle(stringResource(R.string.alignment_requests))
    for (request in jobs) {
        Column(
            Modifier.fillMaxWidth().clickable {
                onOpen(request.id)
            }.padding(vertical = 8.dp).testTag("alignment.job.${request.id}"),
        ) {
            Text(request.title)
            Text(
                alignmentStatusLine(request),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
    }
}

@Composable
private fun ResetDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.start_a_new_alignment)) },
        text = { Text(stringResource(R.string.this_clears_the_local_draft_submitted_requests_stay_in_the)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.new_alignment)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun Footnote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The status, progress, hints, error and the import of a job (`CloudAlignmentStatus`). */
@Composable
fun CloudAlignmentStatusView(job: CloudAlignmentJob, result: ResultImport, onImport: () -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(alignmentStatusText(job), modifier = Modifier.testTag("alignment.status"))
        LinearProgressIndicator(progress = { job.progress / PROGRESS_TOTAL }, modifier = Modifier.fillMaxWidth())
        alignmentRemainingText(job)?.let { Footnote(it) }
        if (!job.terminal) Footnote(stringResource(R.string.progress_follows_processing_stages_the_alignment_stage_may))
        if (job.state == CloudAlignmentStatus.SUCCEEDED_WITH_REVIEW) {
            Text(
                stringResource(R.string.listen_to_the_result_and_review_uncertain_word_timings),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        job.errorCode?.let {
            Text(localizedMessage(CloudAlignmentClient.message(it)).orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        if (job.succeeded) {
            Button(onClick = onImport, enabled = !result.downloading, modifier = Modifier.testTag("alignment.import")) {
                Text(stringResource(R.string.download_and_import_book))
            }
        }
        if (result.downloading) InlineProgress(Localize.text(context, "Downloading book…"))
        localizedMessage(result.error)?.let {
            Text(it, Modifier.presentsError(it), color = MaterialTheme.colorScheme.error)
        }
    }
}

/** One request of the list (`CloudAlignmentJobView`). */
@Composable
fun CloudAlignmentJobScreen(navController: NavController, viewModel: CloudAlignmentJobViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.startPolling()
        onStopOrDispose { viewModel.stopPolling() }
    }
    LaunchedEffect(state.result.imported) {
        val item = state.result.imported ?: return@LaunchedEffect
        viewModel.consumeImported()
        navController.navigate(Route.BookDetail(item.id.toString()))
    }
    LibraryLimitSheet(state.result.limit, onDismiss = viewModel::dismissLimit)
    val job = state.job
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("alignment.job"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (job == null) {
            InlineProgress(localizedMessage(CloudAlignmentStatus.UNKNOWN.text).orEmpty())
        } else {
            Text(job.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (job.state == CloudAlignmentStatus.UPLOADED) {
                Button(
                    onClick = viewModel::start,
                    enabled = !state.starting,
                    modifier = Modifier.testTag("alignment.generate"),
                ) {
                    Text(stringResource(R.string.generate_alignment))
                }
            }
            if (job.isCatalogBook) {
                CatalogBookNotice(job.catalogBookId) { navController.openPage(Route.CatalogBook(it)) }
            } else {
                CloudAlignmentStatusView(job, state.result, onImport = viewModel::importResult)
            }
        }
        state.error?.let { Text(localizedMessage(it).orEmpty(), color = MaterialTheme.colorScheme.error) }
    }
}
