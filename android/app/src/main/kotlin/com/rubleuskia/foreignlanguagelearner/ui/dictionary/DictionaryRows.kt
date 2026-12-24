package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryListing
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DueLabel
import com.rubleuskia.foreignlanguagelearner.data.dictionary.ShortDuration

/** "%d d", "%d h" or "%d min". */
@Composable
fun shortDuration(seconds: Double): String {
    val duration = ShortDuration.of(seconds)
    return when (duration.unit) {
        ShortDuration.Unit.DAYS -> stringResource(R.string.d_d, duration.value)
        ShortDuration.Unit.HOURS -> stringResource(R.string.d_h, duration.value)
        ShortDuration.Unit.MINUTES -> stringResource(R.string.d_min_22cb980a, duration.value)
    }
}

@Composable
internal fun EmptyNotice(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
}

/** The status line a row shows in place of a missing translation (`TranslationStatusLabel`). */
@Composable
fun translationStatusText(entry: DictionaryEntryEntity): String = when (entry.translationStatus) {
    TranslationStatus.PENDING, TranslationStatus.TRANSLATING -> stringResource(R.string.translation_will_appear_later)
    TranslationStatus.NEEDS_DOWNLOAD -> stringResource(R.string.language_download_needed)
    TranslationStatus.FAILED -> stringResource(R.string.translation_failed)
    TranslationStatus.UNSUPPORTED -> stringResource(R.string.automatic_translation_unavailable)
    TranslationStatus.READY -> stringResource(R.string.no_translation_yet)
}

@Composable
internal fun dueText(due: DueLabel): String? = when (due) {
    DueLabel.None -> null
    DueLabel.New -> stringResource(R.string.new__c2a6b03f)
    DueLabel.Learnt -> stringResource(R.string.learnt_58112dec)
    DueLabel.CheckDue -> stringResource(R.string.check_is_due)
    DueLabel.ToRepeat -> stringResource(R.string.to_repeat)
    is DueLabel.In -> stringResource(R.string.`in`, shortDuration(due.seconds))
}

@Composable
internal fun DictionaryRow(entry: DictionaryEntryEntity, due: DueLabel, onOpen: () -> Unit, onDelete: () -> Unit) {
    // Plain `remember`, not `rememberSwipeToDismissBoxState`: that one is saveable, and the lazy list keeps the
    // saved state of a row that left it. A row swiped away is removed while still at `EndToStart`; brought back by
    // Undo it would be restored dismissed and delete itself again. A returning row must start settled.
    val density = LocalDensity.current
    val positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember(entry.id, density) {
        SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, density, positionalThreshold = positionalThreshold)
    }
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) onDelete()
    }
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.delete_f6fdbe48),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .clickable(onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("dictionary.entry.${entry.text}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(entry.text, style = MaterialTheme.typography.bodyLarge)
                val shown = DictionaryListing.showsTranslation(entry)
                val translation = if (shown) entry.translationText.orEmpty() else translationStatusText(entry)
                Text(
                    translation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("dictionary.row-translation"),
                )
                dueText(due)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("dictionary.cooldown"),
                    )
                }
            }
            LevelDots(entry.learningLevel)
        }
    }
}

/** Four dots, the filled ones up to the level (`LevelDots` on iOS). */
@Composable
fun LevelDots(level: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (dot in LearningLevel.NEW..LearningLevel.LEARNT) {
            Box(
                Modifier
                    .size(8.dp)
                    .background(
                        if (dot <= level) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape,
                    ),
            )
        }
    }
}
