package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import com.rubleuskia.foreignlanguagelearner.ui.common.BundledCovers
import java.io.File

/** The cover row of the review step: six bundled covers, the ZIP's own cover, an uploaded image (`BookCoverPicker`). */
@Composable
fun BookCoverPicker(
    selection: CoverChoice,
    archiveCover: File?,
    onSelect: (CoverChoice) -> Unit,
    onPickCustom: (android.net.Uri) -> Unit,
) {
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onPickCustom) }
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.cover), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.built_in_covers_work_offline_chapters_use_the_book_cover),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (archiveCover != null) {
                CoverOption(
                    label = stringResource(R.string.cover_found_in_zip),
                    selected = selection == CoverChoice.Archive,
                    tag = "import.cover.archive",
                    onClick = { onSelect(CoverChoice.Archive) },
                ) { BookCoverImage(it, file = archiveCover) }
            }
            (selection as? CoverChoice.Custom)?.let { custom ->
                CoverOption(
                    label = stringResource(
                        R.string.uploaded_cover,
                    ),
                    selected = true,
                    tag = "import.cover.custom",
                    onClick = {
                    },
                ) {
                    BookCoverImage(it, data = custom.data)
                }
            }
            BookCoverService.bundled.forEach { name ->
                CoverOption(
                    label = stringResource(BundledCovers.label(name)),
                    selected = (selection as? CoverChoice.Bundled)?.name == name,
                    tag = "import.cover.$name",
                    onClick = { onSelect(CoverChoice.Bundled(name)) },
                ) { BookCoverImage(it, bundledName = name) }
            }
        }
        OutlinedButton(
            onClick = { picker.launch(arrayOf("image/*")) },
            modifier = Modifier.padding(top = 12.dp).testTag("import.cover.upload"),
        ) { Text(stringResource(R.string.upload_cover)) }
    }
}

@Composable
private fun CoverOption(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    image: @Composable (Modifier) -> Unit,
) {
    val border = if (selected) {
        BorderStroke(
            2.dp,
            MaterialTheme.colorScheme.primary,
        )
    } else {
        BorderStroke(1.dp, Color.Transparent)
    }
    Column(
        Modifier.width(72.dp).clickable(onClick = onClick).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        image(Modifier.size(64.dp, 88.dp).clip(RoundedCornerShape(6.dp)).border(border, RoundedCornerShape(6.dp)))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
