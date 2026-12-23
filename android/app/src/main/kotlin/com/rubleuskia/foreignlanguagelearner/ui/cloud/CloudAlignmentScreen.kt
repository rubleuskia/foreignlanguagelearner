package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import java.util.Locale

private const val PROGRESS_TOTAL = 100f
private const val BYTES_PER_MB = 1_000_000.0
private val audioTypes = arrayOf("audio/*", "application/zip", "application/x-zip-compressed")
private val textTypes = arrayOf("text/plain", "application/epub+zip")

/** The cloud alignment wizard (`CloudAlignmentView`): files, upload, generate, the status and the request list. */
@Composable
fun CloudAlignmentScreen(navController: NavController, viewModel: CloudAlignmentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val alignment = state.alignment
    val draft = alignment.draft
    val context = LocalContext.current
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
    val filesEnabled = !alignment.locked && !alignment.working
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("alignment.screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.upload_matching_book_audio_and_text_to_create_synchronized))
        Footnote(stringResource(R.string.txt_or_epub_mp3_m4a_wav_or_audio_zip_100_mb_maximum))
        SectionTitle(stringResource(R.string.n_1_choose_files))
        OutlinedTextField(
            value = draft.title,
            onValueChange = viewModel::setTitle,
            label = { Text(Localize.text(context, "Book title")) },
            enabled = filesEnabled,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("alignment.title"),
        )
        Text(stringResource(R.string.source_language), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            for (code in viewModel.languages) {
                FilterChip(
                    selected = draft.language == code,
                    onClick = { viewModel.setLanguage(code) },
                    enabled = filesEnabled,
                    label = { Text(SourceLanguage.name(code, Locale.getDefault().language)) },
                    modifier = Modifier.testTag("alignment.language.$code"),
                )
            }
        }
        OutlinedButton(
            onClick = { pickAudio.launch(audioTypes) },
            enabled = filesEnabled,
            modifier = Modifier.fillMaxWidth().testTag("alignment.audio"),
        ) { Text(draft.audioName ?: stringResource(R.string.choose_audio_or_audio_zip)) }
        OutlinedButton(
            onClick = { pickText.launch(textTypes) },
            enabled = filesEnabled,
            modifier = Modifier.fillMaxWidth().testTag("alignment.text"),
        ) { Text(draft.textName ?: stringResource(R.string.choose_txt_or_epub)) }
        Footnote(stringResource(R.string.zip_tracks_are_joined_in_filename_order_1_2_10_use_matching))
        SectionTitle(stringResource(R.string.n_2_upload_artifacts))
        draft.packageBytes?.let { Text(stringResource(R.string.prepared_zip_1f_mb, it / BYTES_PER_MB)) }
        val job = draft.job
        if (job != null && job.state != CloudAlignmentStatus.AWAITING_UPLOAD) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.artifacts_uploaded), Modifier.padding(start = 8.dp))
            }
        } else {
            Button(
                onClick = viewModel::upload,
                enabled = alignment.canUpload && !alignment.working,
                modifier = Modifier.testTag("alignment.upload"),
            ) { Text(stringResource(R.string.upload_artifacts)) }
        }
        SectionTitle(stringResource(R.string.n_3_generate_alignment))
        when {
            job == null -> Text(stringResource(R.string.upload_both_artifacts_first), color = MaterialTheme.colorScheme.onSurfaceVariant)
            job.state == CloudAlignmentStatus.UPLOADED -> Button(
                onClick = viewModel::start,
                enabled = !alignment.working,
                modifier = Modifier.testTag("alignment.generate"),
            ) { Text(stringResource(R.string.generate_alignment)) }
            job.state != CloudAlignmentStatus.AWAITING_UPLOAD -> CloudAlignmentStatusView(
                job,
                state.result,
                onImport = { viewModel.importResult(job) },
            )
        }
        if (alignment.working) InlineProgress(localizedMessage(alignment.activity).orEmpty())
        (alignment.error ?: alignment.statusError)?.let { error ->
            Text(localizedMessage(error).orEmpty(), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("alignment.error"))
            TextButton(onClick = viewModel::refresh, enabled = !alignment.working) { Text(stringResource(R.string.refresh_status)) }
        }
        if (alignment.jobs.isNotEmpty()) {
            SectionTitle(stringResource(R.string.alignment_requests))
            for (request in alignment.jobs) {
                Column(
                    Modifier.fillMaxWidth().clickable { navController.navigate(Route.CloudAlignmentJob(request.id)) }
                        .padding(vertical = 8.dp).testTag("alignment.job.${request.id}"),
                ) {
                    Text(request.title)
                    Text(
                        localizedMessage(request.statusText).orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
        }
        OutlinedButton(onClick = { confirmingReset = true }, enabled = !alignment.working, modifier = Modifier.testTag("alignment.reset")) {
            Text(stringResource(R.string.new_alignment))
        }
        Footnote(stringResource(R.string.you_can_close_the_app_during_processing_reopen_this_screen))
    }
    if (confirmingReset) {
        AlertDialog(
            onDismissRequest = { confirmingReset = false },
            title = { Text(stringResource(R.string.start_a_new_alignment)) },
            text = { Text(stringResource(R.string.this_clears_the_local_draft_submitted_requests_stay_in_the)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingReset = false
                        viewModel.reset()
                    },
                ) { Text(stringResource(R.string.new_alignment)) }
            },
            dismissButton = { TextButton(onClick = { confirmingReset = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun Footnote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The status, progress, hints, error and the import of a job (`CloudAlignmentStatus`). */
@Composable
fun CloudAlignmentStatusView(job: CloudAlignmentJob, result: ResultImport, onImport: () -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(localizedMessage(job.statusText).orEmpty(), modifier = Modifier.testTag("alignment.status"))
        LinearProgressIndicator(progress = { job.progress / PROGRESS_TOTAL }, modifier = Modifier.fillMaxWidth())
        if (!job.terminal) Footnote(stringResource(R.string.progress_follows_processing_stages_the_alignment_stage_may))
        if (job.state == CloudAlignmentStatus.SUCCEEDED_WITH_REVIEW) {
            Text(stringResource(R.string.listen_to_the_result_and_review_uncertain_word_timings), style = MaterialTheme.typography.bodySmall)
        }
        job.errorCode?.let { Text(localizedMessage(CloudAlignmentClient.message(it)).orEmpty(), color = MaterialTheme.colorScheme.error) }
        if (job.succeeded) {
            Button(onClick = onImport, enabled = !result.downloading, modifier = Modifier.testTag("alignment.import")) {
                Text(stringResource(R.string.download_and_import_book))
            }
        }
        if (result.downloading) InlineProgress(Localize.text(context, "Downloading book…"))
        result.error?.let { Text(localizedMessage(it).orEmpty(), color = MaterialTheme.colorScheme.error) }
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
                Button(onClick = viewModel::start, enabled = !state.starting, modifier = Modifier.testTag("alignment.generate")) {
                    Text(stringResource(R.string.generate_alignment))
                }
            }
            CloudAlignmentStatusView(job, state.result, onImport = viewModel::importResult)
        }
        state.error?.let { Text(localizedMessage(it).orEmpty(), color = MaterialTheme.colorScheme.error) }
    }
}
