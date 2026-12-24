package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R

/** The line of the first load, while the list has no books yet. */
@Composable
internal fun CatalogFirstLoad() {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.padding(end = 12.dp))
        Text(stringResource(R.string.loading_catalog))
    }
}

/** The hint of a search without a result. */
@Composable
internal fun CatalogNothingFound() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("catalog.empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.no_books_found), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.try_another_search),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
