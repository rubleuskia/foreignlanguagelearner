package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.Intent
import androidx.lifecycle.ViewModel
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImport
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A YouTube link shared to the app (`ACTION_SEND text/plain`) or opened with it (`ACTION_VIEW` on `youtu.be` and
 * `youtube.com`), the Android counterpart of the Safari share extension (plan 4.2): `MainActivity` posts it, the
 * shell opens the import screen on it and clears it.
 */
@Singleton
class YouTubeIncomingLinks @Inject constructor() {
    private val state = MutableStateFlow<String?>(null)

    /** The pending link, already known to name a video. */
    val pending: StateFlow<String?> = state

    /** Records the video link of [intent], if it carries one; returns whether it did. */
    fun accept(intent: Intent?): Boolean {
        val link = link(intent) ?: return false
        state.value = link
        return true
    }

    fun clear() {
        state.value = null
    }

    companion object {
        private val urlPattern = Regex("https://\\S+")

        /** The first YouTube video link in a shared text or the opened URL, as the watch URL of its video. */
        fun link(intent: Intent?): String? {
            val candidates = when (intent?.action) {
                Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                    urlPattern.findAll(text).map { it.value }.toList()
                }.orEmpty()
                Intent.ACTION_VIEW -> listOfNotNull(intent.dataString)
                else -> emptyList()
            }
            return candidates.firstNotNullOfOrNull(YouTubeImport::videoID)?.let(YouTubeImport::watchURL)
        }
    }
}

/** Hands the singleton to the shell, which has no injection point of its own. */
@HiltViewModel
class YouTubeIncomingLinkViewModel @Inject constructor(val links: YouTubeIncomingLinks) : ViewModel()
