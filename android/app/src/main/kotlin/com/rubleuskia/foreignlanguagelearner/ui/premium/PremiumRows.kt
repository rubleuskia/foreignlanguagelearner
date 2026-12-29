package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun PremiumSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
internal fun ValueRow(@StringRes title: Int, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(stringResource(title), Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun DateRow(@StringRes title: Int, epochSeconds: Long) = ValueRow(title, date(epochSeconds))

@Composable
internal fun Footnote(@StringRes text: Int) = Footnote(stringResource(text))

@Composable
internal fun Footnote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun date(epochSeconds: Long): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
    .withLocale(LocalConfiguration.current.locales[0])
    .format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))

@Composable
internal fun StorageLine(storage: CloudAlignmentUsage.Used) {
    val context = LocalContext.current
    Text(
        stringResource(
            R.string.your_books_in_the_cloud_of,
            Formatting.storage(context, storage.used),
            Formatting.storage(context, storage.limit),
        ),
        Modifier.testTag("premium.storage"),
    )
}

@Composable
internal fun StorageButton(actions: PremiumActions) {
    TextButton(onClick = actions.manageStorage, modifier = Modifier.testTag("premium.storage.manage")) {
        Text(stringResource(R.string.manage_cloud_storage))
    }
}

/** Hours with at most one decimal, in the numbers of the interface language. */
@Composable
internal fun hours(seconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
        .format(seconds.toDouble() / SECONDS_PER_HOUR)
}

internal const val SECONDS_PER_HOUR = 3600L
