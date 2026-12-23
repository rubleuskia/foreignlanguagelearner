package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImport

/** The ⋮ menu of a YouTube item (`YouTubeResourceMenu`): open the video on YouTube, replace the subtitles. */
@Composable
fun YouTubeResourceMenu(item: LearningItemEntity, onUpdateSubtitles: () -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    IconButton(onClick = { expanded = true }, modifier = modifier.testTag("youtube.actions")) {
        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.youtube_actions))
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        youtubeURL(item)?.let { url ->
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_on_youtube)) },
                leadingIcon = { Icon(Icons.Filled.OpenInNew, contentDescription = null) },
                onClick = {
                    expanded = false
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                },
                modifier = Modifier.testTag("youtube.open-on-youtube"),
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.update_subtitles)) },
            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
            onClick = {
                expanded = false
                onUpdateSubtitles()
            },
            modifier = Modifier.testTag("youtube.update-subtitles"),
        )
    }
}

/** `LearningItem.youtubeURL`: the recorded source link when it names the same video, else the watch URL. */
fun youtubeURL(item: LearningItemEntity): String? {
    val id = item.youtubeVideoID ?: return null
    if (YouTubeImport.videoID(YouTubeImport.watchURL(id)) != id) return null
    val source = item.youtubeSourceURL
    return if (source != null && YouTubeImport.videoID(source) == id) source else YouTubeImport.watchURL(id)
}
