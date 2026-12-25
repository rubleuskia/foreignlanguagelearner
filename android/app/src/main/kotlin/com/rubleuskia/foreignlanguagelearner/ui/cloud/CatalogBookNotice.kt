package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R

/**
 * The learner's audio is the provider's recording of a prepared catalog book: said in place of the upload, and in
 * place of the status of a request that the server ended for the same reason. The book is taken from the catalog.
 */
@Composable
internal fun CatalogBookNotice(bookId: String?, onOpen: (String) -> Unit) {
    Text(
        stringResource(R.string.this_book_is_already_in_the_catalog_with_its_audio_and_text),
        Modifier.testTag("alignment.catalogBook"),
    )
    if (bookId != null) {
        Button(onClick = { onOpen(bookId) }, modifier = Modifier.testTag("alignment.openCatalogBook")) {
            Text(stringResource(R.string.open_it_in_the_catalog))
        }
    }
}
