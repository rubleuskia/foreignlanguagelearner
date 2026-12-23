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

/** Stubs of the tabs and practice screens whose real screens arrive in phases 6–9. */
/** The stub of the Dictionary tab, whose screen arrives in phase 5. */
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
fun CatalogScreen() = PlaceholderScreen(R.string.catalog, tag = "catalog.screen")

@Composable
fun PracticeScreen() = PlaceholderScreen(R.string.repeat_phrases, tag = "practice.screen")

@Composable
fun ListeningScreen() = PlaceholderScreen(R.string.listening_practice, tag = "listening.screen")
fun DictionaryScreen() = PlaceholderScreen(R.string.dictionary, tag = "dictionary.screen")
