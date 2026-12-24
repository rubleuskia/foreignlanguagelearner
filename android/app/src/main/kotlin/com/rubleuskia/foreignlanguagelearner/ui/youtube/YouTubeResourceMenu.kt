package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R

/** The ⋮ menu of a YouTube item (`YouTubeResourceMenu`): replace the subtitles. */
@Composable
fun YouTubeResourceMenu(onUpdateSubtitles: () -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }, modifier = modifier.testTag("youtube.actions")) {
        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.youtube_actions))
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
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
