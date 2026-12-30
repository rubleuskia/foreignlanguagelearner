package com.rubleuskia.foreignlanguagelearner.cloud

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.cloud.CloudAlignmentFiles
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

/** The alignment routes the wizard calls; [CloudAlignmentClient] in the app, a fake in tests. */
interface CloudAlignmentRemote {
    suspend fun jobs(): List<CloudAlignmentJob>

    suspend fun status(id: String): CloudAlignmentJob

    suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String): CloudAlignmentJob

    suspend fun upload(id: String, file: File): CloudAlignmentJob

    suspend fun complete(id: String): CloudAlignmentJob

    suspend fun start(id: String): CloudAlignmentJob

    /** The aligned package of a finished job; the caller deletes the file. */
    suspend fun download(id: String): File

    /** The prepared catalog book that audio files with these SHA-256 are, or null. */
    suspend fun recognize(audioSha256: List<String>): CatalogBook?

    /** What the person has used of the hours, the books of the day and the cloud storage. */
    suspend fun usage(): CloudAlignmentUsage

    /** Removes the job and its files from the cloud. */
    suspend fun delete(id: String)
}

class ClientCloudAlignmentRemote(private val client: CloudAlignmentClient) : CloudAlignmentRemote {
    override suspend fun jobs(): List<CloudAlignmentJob> = client.jobs()

    override suspend fun status(id: String): CloudAlignmentJob = client.status(id)

    override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String) =
        client.create(title, language, sizeBytes, sha256, key)

    override suspend fun upload(id: String, file: File): CloudAlignmentJob = client.upload(id, file)

    override suspend fun complete(id: String): CloudAlignmentJob = client.complete(id)

    override suspend fun start(id: String): CloudAlignmentJob = client.start(id)

    override suspend fun download(id: String): File = client.download(id)

    override suspend fun recognize(audioSha256: List<String>): CatalogBook? = client.recognize(audioSha256)

    override suspend fun usage(): CloudAlignmentUsage = client.usage()

    override suspend fun delete(id: String) = client.delete(id)
}

/** The wizard's draft, saved as `draft.json` after every step so a restart resumes where the learner stopped. */
@Serializable
data class CloudAlignmentDraft(
    val title: String = "",
    val language: String = "pl",
    /** The staged audio file name under the alignment directory, and the name the learner picked. */
    val audio: String? = null,
    val audioName: String? = null,
    val text: String? = null,
    val textName: String? = null,
    /** The prepared catalog book the chosen audio is, as the server recognized it: these files are not sent. */
    val catalogBook: CatalogBook? = null,
    /** The idempotency key of the create request: a retry after an ambiguous outcome returns the same job. */
    val key: String = UUID.randomUUID().toString().lowercase(Locale.ROOT),
    val packageBytes: Long? = null,
    val packageSHA256: String? = null,
    val job: CloudAlignmentJob? = null,
) {
    /** The title once [fileName] is the text: one taken from the previous file follows the new one, a typed one stays. */
    fun titleFor(fileName: String): String =
        if (title.isEmpty() || title == textName?.let(::titleOfFile)) titleOfFile(fileName) else title

    private fun titleOfFile(name: String): String = name.substringBeforeLast('.')
}

/** The wizard as the screen sees it (`CloudAlignmentModel` on iOS). */
data class CloudAlignmentState(
    val draft: CloudAlignmentDraft = CloudAlignmentDraft(),
    val working: Boolean = false,
    /** The English key of the step in progress; the screen localizes it. */
    val activity: String = "",
    val error: LocalizableMessage? = null,
    val statusError: LocalizableMessage? = null,
    /** Set when the account has no Premium or no hours left; the screen shows the limits. */
    val limit: LibraryLimit? = null,
    /**
     * The request was refused because the person's cloud storage is full ([error] says so): the screen offers the
     * books in the cloud, and the upload can be repeated once one of them is deleted.
     */
    val storageFull: Boolean = false,
    val jobs: List<CloudAlignmentJob> = emptyList(),
) {
    /** The files are frozen once the package was built or the request created. */
    val locked: Boolean get() = draft.packageSHA256 != null || draft.job != null

    /** A book was already sent: its status and result are open without Premium. */
    val hasRequests: Boolean get() = draft.job != null || jobs.isNotEmpty()

    val canUpload: Boolean
        get() = draft.audio != null && draft.text != null && draft.catalogBook == null &&
            draft.title.trim().length in 1..MAXIMUM_TITLE_LENGTH

    private companion object {
        const val MAXIMUM_TITLE_LENGTH = 200
    }
}

/**
 * The cloud alignment wizard: pick the audio and the text, build the ZIP, create the request, upload with the presigned
 * PUT, mark it complete, start the alignment and follow its status. Every step writes the draft first, so a crash or
 * a kill between two network calls resumes without duplicating the request.
 *
 * The steps run in the [scope] of the profile: the learner may leave the screen, which shows the same step on return.
 * A closing profile cancels the step and waits for it; the draft continues when the profile opens again.
 */
class CloudAlignmentModel(
    private val remote: CloudAlignmentRemote,
    private val directory: File,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(CloudAlignmentState())
    val state: StateFlow<CloudAlignmentState> = _state.asStateFlow()
    private val stateFile = File(directory, DRAFT_FILE_NAME)
    private val working = Mutex()

    /** The account must not change during a step: its next request would go out in the name of the new account. */
    val busy: Boolean get() = _state.value.working

    init {
        if (stateFile.exists()) {
            runCatching { json.decodeFromString(CloudAlignmentDraft.serializer(), stateFile.readText()) }
                .onSuccess { draft -> _state.update { it.copy(draft = draft) } }
                .onFailure { error -> _state.update { it.copy(error = error.localizableMessage) } }
        }
    }

    @Synchronized
    private fun save() {
        if (!directory.isDirectory && !directory.mkdirs()) throw java.io.IOException("Cannot create $directory")
        val temporary = File(directory, "$DRAFT_FILE_NAME.tmp")
        temporary.writeText(json.encodeToString(CloudAlignmentDraft.serializer(), _state.value.draft))
        if (!temporary.renameTo(stateFile)) {
            temporary.copyTo(stateFile, overwrite = true)
            temporary.delete()
        }
    }

    private suspend fun saveQuietly() {
        try {
            withContext(Dispatchers.IO) { save() }
        } catch (error: java.io.IOException) {
            _state.update { it.copy(error = error.localizableMessage) }
        }
    }

    fun setTitle(title: String): Job {
        _state.update { it.copy(draft = it.draft.copy(title = title)) }
        return scope.launch { saveQuietly() }
    }

    fun setLanguage(language: String): Job {
        _state.update { it.copy(draft = it.draft.copy(language = language)) }
        return scope.launch { saveQuietly() }
    }

    /** Stages the selected audio (or audio ZIP) or text; the file is checked before it replaces the previous one. */
    fun select(source: ImportSource, audio: Boolean): Job = scope.launch { stage(source, audio) }

    private suspend fun stage(source: ImportSource, audio: Boolean) = step(CHECKING_FILE, allowLocked = false) {
        val name = withContext(Dispatchers.IO) { CloudAlignmentFiles.stage(source, audio, directory) }
        val previous = if (audio) _state.value.draft.audio else _state.value.draft.text
        _state.update { state ->
            val draft = state.draft
            state.copy(
                draft = if (audio) {
                    draft.copy(audio = name, audioName = source.displayName, catalogBook = null)
                } else {
                    draft.copy(
                        text = name,
                        textName = source.displayName,
                        title = draft.titleFor(source.displayName),
                    )
                },
            )
        }
        withContext(Dispatchers.IO) { save() }
        if (previous != null) File(directory, previous).delete()
        if (audio) recognize(name)
    }

    /**
     * Asks once for the audio just chosen whether it is a prepared catalog book, before anything is packed. No answer
     * stops nobody: the server checks the files that arrive.
     */
    private suspend fun recognize(audio: String) {
        val book = try {
            remote.recognize(withContext(Dispatchers.IO) { CloudAlignmentFiles.audioHashes(File(directory, audio)) })
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            null
        } ?: return
        _state.update { it.copy(draft = it.draft.copy(catalogBook = book)) }
        withContext(Dispatchers.IO) { save() }
    }

    /** Builds the package once, creates the request once and uploads while the job still awaits the upload. */
    fun upload(): Job = scope.launch { packAndUpload() }

    private suspend fun packAndUpload() {
        val current = _state.value
        if (!current.canUpload) return
        val audio = current.draft.audio ?: return
        val text = current.draft.text ?: return
        step("Preparing files…") {
            val draft = _state.value.draft
            val prepared = if (draft.packageBytes != null && draft.packageSHA256 != null) {
                CloudAlignmentFiles.Package(draft.packageBytes, draft.packageSHA256)
            } else {
                val built = withContext(Dispatchers.IO) { CloudAlignmentFiles.buildPackage(audio, text, directory) }
                _state.update {
                    it.copy(
                        draft = it.draft.copy(packageBytes = built.bytes, packageSHA256 = built.sha256),
                    )
                }
                withContext(Dispatchers.IO) { save() } // Freeze the exact payload before any ambiguous network outcome.
                built
            }
            if (_state.value.draft.job == null) {
                _state.update { it.copy(activity = "Adding book to queue…") }
                val created = remote.create(draft.title, draft.language, prepared.bytes, prepared.sha256, draft.key)
                _state.update { it.copy(draft = it.draft.copy(job = created)) }
                withContext(Dispatchers.IO) { save() }
            }
            val job = _state.value.draft.job ?: return@step
            var latest = remote.status(job.id)
            _state.update { it.copy(draft = it.draft.copy(job = latest)) }
            withContext(Dispatchers.IO) { save() }
            if (latest.state == CloudAlignmentStatus.AWAITING_UPLOAD) {
                _state.update { it.copy(activity = "Uploading files…") }
                latest = remote.upload(latest.id, File(directory, CloudAlignmentFiles.PACKAGE_NAME))
                _state.update { it.copy(draft = it.draft.copy(job = latest)) }
                withContext(Dispatchers.IO) { save() }
            }
        }
    }

    fun start(): Job = scope.launch {
        val job = _state.value.draft.job ?: return@launch
        step("Adding book to queue…") {
            val started = remote.start(job.id)
            _state.update { it.copy(draft = it.draft.copy(job = started)) }
            withContext(Dispatchers.IO) { save() }
        }
    }

    /** The latest status of the draft's job and the job list; a PUT that finished just before a kill is completed. */
    suspend fun refresh() {
        if (working.isLocked) return
        try {
            val job = _state.value.draft.job
            if (job != null) {
                var latest = remote.status(job.id)
                if (latest.state == CloudAlignmentStatus.AWAITING_UPLOAD) {
                    runCatching { remote.complete(job.id) }.getOrNull()?.let { latest = it }
                }
                if (working.isLocked || _state.value.draft.job?.id != job.id) return
                _state.update { it.copy(draft = it.draft.copy(job = latest)) }
                withContext(Dispatchers.IO) { save() }
            }
            val jobs = remote.jobs()
            _state.update { it.copy(jobs = jobs, statusError = null) }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(statusError = error.localizableMessage) }
        }
    }

    /** "New alignment": clears the draft and its files; submitted requests stay in the list. */
    fun reset(): Job? {
        if (working.isLocked) return null
        val previous = _state.value.draft
        _state.update { it.copy(draft = CloudAlignmentDraft(), error = null, storageFull = false) }
        return scope.launch { clear(previous) }
    }

    private suspend fun clear(previous: CloudAlignmentDraft) {
        try {
            withContext(Dispatchers.IO) {
                save()
                for (name in listOfNotNull(previous.audio, previous.text, CloudAlignmentFiles.PACKAGE_NAME)) {
                    File(directory, name).delete()
                }
            }
        } catch (error: java.io.IOException) {
            _state.update { it.copy(error = error.localizableMessage) }
        }
    }

    fun showLimit(limit: LibraryLimit?) = _state.update { it.copy(limit = limit) }

    /** The result package of a finished job; the caller imports and deletes it. */
    suspend fun download(jobId: String): File = remote.download(jobId)

    /** The latest status of any request of the list (the job page), without touching the draft. */
    suspend fun remoteStatus(jobId: String): CloudAlignmentJob = remote.status(jobId)

    /** Reaches the server even when the page that asked for it is left. */
    suspend fun remoteStart(jobId: String): CloudAlignmentJob = scope.async { remote.start(jobId) }.await()

    /** The person's books in the cloud, the one that holds the most storage first. */
    suspend fun stored(): List<CloudAlignmentJob> =
        remote.jobs().sortedWith(compareByDescending<CloudAlignmentJob> { it.storedBytes ?: 0L }.thenBy { it.title })

    suspend fun usage(): CloudAlignmentUsage = remote.usage()

    /**
     * Deletes a book from the cloud, which frees its storage; the book on this device is not touched. Reaches the
     * server even when the page that asked for it is left. The wizard's own request is not deleted in the middle of a
     * step of it; once it is deleted, the chosen files stay and can be sent again as a new request.
     */
    suspend fun deleteFromCloud(jobId: String) {
        if (working.isLocked && _state.value.draft.job?.id == jobId) {
            throw CloudAlignmentException(
                CloudAlignmentClient.ALIGNMENT_IN_PROGRESS,
                CloudAlignmentClient.DELETE_IN_PROGRESS,
            )
        }
        scope.async {
            remote.delete(jobId)
            forget(jobId)
        }.await()
    }

    private suspend fun forget(jobId: String) {
        val own = _state.value.draft.job?.id == jobId
        _state.update { state ->
            state.copy(
                // A new key: the old one would answer with the request that is gone.
                draft = if (own) state.draft.copy(job = null, key = CloudAlignmentDraft().key) else state.draft,
                jobs = state.jobs.filter { it.id != jobId },
                // There is room again: the refused upload can be repeated.
                error = state.error.takeIf { !state.storageFull },
                storageFull = false,
            )
        }
        if (own) saveQuietly()
    }

    /** One step at a time: `working` with its activity text, the error cleared before and set on failure. */
    private suspend fun step(activity: String, allowLocked: Boolean = true, block: suspend () -> Unit) {
        if (!working.tryLock()) return
        try {
            if (!allowLocked && _state.value.locked) return
            _state.update { it.copy(working = true, activity = activity, error = null, storageFull = false) }
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: LibraryLimitException) {
            _state.update { it.copy(limit = error.limit) }
        } catch (error: CloudAlignmentException) {
            val full = error.code == CloudAlignmentClient.STORAGE_LIMIT_REACHED
            _state.update { it.copy(error = error.localizableMessage, storageFull = full) }
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(error = error.localizableMessage) }
        } finally {
            _state.update { it.copy(working = false) }
            working.unlock()
        }
    }

    companion object {
        const val DIRECTORY_NAME = "CloudAlignment"
        private const val DRAFT_FILE_NAME = "draft.json"
        private const val CHECKING_FILE = "Checking selected file…"
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }
    }
}
