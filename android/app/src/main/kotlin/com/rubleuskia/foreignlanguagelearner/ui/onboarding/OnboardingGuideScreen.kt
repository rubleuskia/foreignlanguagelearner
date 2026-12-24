package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R

/** "Quick guide" (`OnboardingGuideView`): the four tips as a page, with how to start and where the data lives. */
@Composable
fun OnboardingGuideScreen() {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("onboarding.guide"),
    ) {
        GuideSection(R.string.start_with_any_book) {
            Paragraph(R.string.add_a_recording_together_with_its_text_only_a_txt_or_only)
            Paragraph(R.string.use_the_book_s_menu_to_add_missing_files_or_replace_current)
        }
        OnboardingStep.entries.forEach { step -> GuideSection(step.title) { Paragraph(step.message) } }
        GuideSection(R.string.translation) {
            // The iOS sentence names Apple language packs; on Android the ordinary translation is Google ML Kit.
            Paragraph(R.string.android_ordinary_translation_uses_ml_kit_language_packs)
        }
        GuideSection(R.string.your_data) {
            Paragraph(R.string.your_books_dictionary_and_reading_history_are_stored_on)
        }
    }
}

@Composable
private fun GuideSection(@StringRes title: Int, content: @Composable () -> Unit) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
    content()
}

@Composable
private fun Paragraph(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}
