package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.reader.ChapterPickerSnapshot
import com.rubleuskia.foreignlanguagelearner.ui.common.anchor
import kotlin.math.roundToInt

/**
 * The reader's playback bar (the player row of `BookReaderView` with `NativeTransportControls` and
 * `PlaybackRateMenu`): the track title, the position slider with elapsed and remaining time, the speed
 * menu, skip back and forward ten seconds and play/pause. `compact` is the landscape row on a phone.
 */
@Composable
fun ReaderPlayerBar(
    state: BookPlaybackController.State,
    trackTitle: String?,
    trackDuration: Double,
    onToggle: () -> Unit,
    onSkip: (Double) -> Unit,
    onSeek: (Double) -> Unit,
    onRate: (PlaybackRate) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(modifier = modifier.testTag("reader.player"), tonalElevation = 2.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 8.dp),
        ) {
            if (!compact && trackTitle != null) {
                Text(
                    trackTitle,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("reader.player.track"),
                )
            }
            PositionSlider(state.localPosition, trackDuration, onSeek)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlaybackRateMenu(state.rate, onRate)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.testTag("reader.player.transport").anchor("reader.player.transport"),
                ) {
                    IconButton(
                        onClick = { onSkip(-PlaybackController.SKIP_INTERVAL) },
                        modifier = Modifier.testTag("reader.player.back"),
                    ) {
                        Icon(Icons.Filled.Replay10, contentDescription = stringResource(R.string.back_10_seconds))
                    }
                    FilledIconButton(
                        onClick = onToggle,
                        modifier = Modifier
                            .size(if (compact) 40.dp else 48.dp)
                            .testTag("reader.player.toggle"),
                    ) {
                        if (state.wantsToPlay) {
                            Icon(Icons.Filled.Pause, contentDescription = stringResource(R.string.pause))
                        } else {
                            Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.play))
                        }
                    }
                    IconButton(
                        onClick = { onSkip(PlaybackController.SKIP_INTERVAL) },
                        modifier = Modifier.testTag("reader.player.forward"),
                    ) {
                        Icon(Icons.Filled.Forward10, contentDescription = stringResource(R.string.forward_10_seconds))
                    }
                }
                Box(Modifier.size(width = 64.dp, height = 1.dp))
            }
        }
    }
}

/** The slider follows playback until the thumb is held; letting go seeks once (`isEditing` on iOS). */
@Composable
private fun PositionSlider(position: Double, duration: Double, onSeek: (Double) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val safeDuration = duration.takeIf { it.isFinite() && it > 0 } ?: 1.0
    val shown = if (dragging) dragValue.toDouble() else position.coerceIn(0.0, safeDuration)
    val label = stringResource(R.string.track_playback_position)
    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = shown.toFloat(),
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                dragging = false
                onSeek(dragValue.toDouble())
            },
            valueRange = 0f..safeDuration.toFloat(),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
                .testTag("reader.player.slider")
                .anchor("reader.player.slider"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(ChapterPickerSnapshot.formattedDuration(shown), style = MaterialTheme.typography.labelSmall)
            Text(
                "−" + ChapterPickerSnapshot.formattedDuration((safeDuration - shown).coerceAtLeast(0.0)),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
internal fun PlaybackRateMenu(
    rate: PlaybackRate,
    onRate: (PlaybackRate) -> Unit,
    modifier: Modifier = Modifier,
    tag: String = "reader.player.rate",
) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.playback_speed_751a1ae1, rate.title)
    Box(modifier) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier
                .semantics { contentDescription = description }
                .testTag(tag)
                .anchor(tag),
        ) {
            Text(rate.title, style = MaterialTheme.typography.labelLarge)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PlaybackRate.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title) },
                    onClick = {
                        expanded = false
                        onRate(option)
                    },
                    modifier = Modifier.testTag("$tag.${(option.value * PERCENT).roundToInt()}"),
                )
            }
        }
    }
}

private const val PERCENT = 100
