package com.rubleuskia.foreignlanguagelearner.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R

/** Phase 0 stubs: each tab shows its name until its screens arrive in phases 2–9. */
@Composable
private fun PlaceholderScreen(@StringRes title: Int, tag: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun LibraryScreen() = PlaceholderScreen(R.string.library, tag = "library.screen")

@Composable
fun CatalogScreen() = PlaceholderScreen(R.string.catalog, tag = "catalog.screen")

@Composable
fun DictionaryScreen() = PlaceholderScreen(R.string.dictionary, tag = "dictionary.screen")

@Composable
fun ActivityScreen() = PlaceholderScreen(R.string.activity, tag = "activity.screen")
