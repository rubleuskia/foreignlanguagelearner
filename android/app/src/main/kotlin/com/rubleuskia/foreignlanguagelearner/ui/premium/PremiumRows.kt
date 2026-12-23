package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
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
internal fun ShelfRow(@StringRes title: Int, shelf: LibraryAllowance.Shelf) =
    ValueRow(title, stringResource(R.string.d_of_d, shelf.used, shelf.limit))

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
internal fun Footnote(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun date(epochSeconds: Long): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
    .withLocale(LocalConfiguration.current.locales[0])
    .format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))
