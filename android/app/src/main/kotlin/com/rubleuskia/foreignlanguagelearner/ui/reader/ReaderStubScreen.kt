package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R

/** Phase 3 brings the reader; the stub keeps navigation complete so the library flows can be tested end to end. */
@Composable
fun ReaderStubScreen(viewModel: ReaderStubViewModel = hiltViewModel()) {
    val title by viewModel.title.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(24.dp).testTag("reader.stub")) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("reader.title"))
        Text(
            stringResource(R.string.android_reader_arrives_later, title),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}
