package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.BookCredits

private const val RULES_URL = "https://wolnelektury.pl/info/zasady-wykorzystania/"

/** The source, the people and the licences of a prepared book, as the rules of Wolne Lektury ask. */
@Composable
fun BookCreditsView(credits: BookCredits, modifier: Modifier = Modifier) {
    Column(modifier.testTag("book.credits"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinkButton(stringResource(R.string.source_wolne_lektury), credits.url)
        credits.translator?.let { Credit(stringResource(R.string.translated_by, it)) }
        Credit(stringResource(R.string.read_by, credits.narrator))
        Credit(stringResource(R.string.directed_by, credits.director))
        val text = credits.textLicense
        if (text == null) {
            Credit(stringResource(R.string.the_text_is_in_the_public_domain))
        } else {
            LinkButton(stringResource(R.string.text_license, text.name), text.url)
        }
        for (license in credits.recordingLicenses) {
            LinkButton(stringResource(R.string.recording_license, license.name), license.url)
        }
        BookLicenseNote()
    }
}

/** What the app changed in a book of Wolne Lektury, and the rules of use. */
@Composable
fun BookLicenseNote() {
    Text(
        stringResource(R.string.based_on_a_book_from_wolne_lektury_we_changed_it_the_text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LinkButton(stringResource(R.string.license_and_attribution), RULES_URL)
}

/** "Source and license", closed until tapped. */
@Composable
fun SourceDisclosure(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.source_and_license),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Icon(Icons.Filled.ExpandMore, contentDescription = null)
        }
        if (expanded) content()
    }
}

@Composable
private fun Credit(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun LinkButton(label: String, url: String) {
    val uriHandler = LocalUriHandler.current
    TextButton(onClick = { uriHandler.openUri(url) }) { Text(label) }
}
