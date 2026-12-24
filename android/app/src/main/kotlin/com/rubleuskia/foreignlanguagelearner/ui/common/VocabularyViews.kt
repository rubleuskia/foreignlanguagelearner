package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyState
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyStatistics

/** The banner shown while the reading vocabulary loads or failed (`ReadingVocabularyStatus` on iOS). */
@Composable
fun ReadingVocabularyStatus(state: ReadingVocabularyState, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (state.ready) return
    val error = localizedMessage(state.errorMessage)
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry) { Text(stringResource(R.string.retry_vocabulary_update)) }
        } else {
            InlineProgress(stringResource(R.string.updating_reading_vocabulary))
        }
    }
}

/** Word counts of a text about to be imported (`VocabularyStatisticsView` on iOS). */
@Composable
fun VocabularyStatisticsView(
    statistics: VocabularyStatistics?,
    totalStudied: Int,
    language: String,
    ready: Boolean,
    error: String?,
    showsBars: Boolean,
    modifier: Modifier = Modifier,
) {
    val localizedError = localizedMessage(error)
    when {
        localizedError != null -> Text(
            localizedError,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = modifier,
        )
        ready && statistics != null && showsBars -> Column(modifier.fillMaxWidth().testTag("vocabulary.statistics")) {
            BookStatisticBar(
                stringResource(R.string.new_words),
                statistics.new,
                statistics.total,
                MaterialTheme.colorScheme.primary,
            )
            BookStatisticBar(
                stringResource(R.string.saved_phrases),
                0,
                0,
                MaterialTheme.colorScheme.secondary,
                Modifier.padding(top = 16.dp),
            )
            BookStatisticBar(
                stringResource(R.string.studied_words),
                statistics.total - statistics.new,
                statistics.total,
                MaterialTheme.colorScheme.onSurface,
                Modifier.padding(top = 16.dp),
            )
            Text(
                pluralStringResource(R.plurals.d_unique_words, statistics.total, statistics.total),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        ready && statistics != null -> Column(modifier) {
            Text(
                stringResource(
                    R.string.unique_words_d_new_d_studied_d,
                    statistics.total,
                    statistics.new,
                    statistics.total - statistics.new,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vocabulary.statistics"),
            )
            Text(
                stringResource(R.string.studied_from_read_texts_d, language, totalStudied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vocabulary.total"),
            )
        }
        else -> InlineProgress(stringResource(R.string.counting_words), modifier)
    }
}
