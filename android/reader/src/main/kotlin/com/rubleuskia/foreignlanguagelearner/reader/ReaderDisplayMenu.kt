package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The reader's single "Aa" menu (`ReaderDisplayMenu` on iOS): text size in steps of 0.125 between
 * 0.75 and 1.75, the layout (pages or vertical), the new-word marks and automatic sentence
 * translation, which only works on pages. Readers without translation (`onAutoTranslateChange ==
 * null`) get text size only, as on iOS.
 */
@Composable
fun ReaderDisplayMenu(
    fontScale: Double,
    onFontScaleChange: (Double) -> Unit,
    layout: ReaderTextLayout,
    onLayoutChange: (ReaderTextLayout) -> Unit,
    showsNewWords: Boolean,
    onShowsNewWordsChange: (Boolean) -> Unit,
    autoTranslate: Boolean,
    onAutoTranslateChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.reader_reading_options)
    val percent = "${(fontScale * PERCENT).roundToInt()} %"
    Box(modifier) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                .semantics {
                    contentDescription = label
                    stateDescription = percent
                }
                .testTag("reader.options")
                .readerAnchor("reader.options"),
        ) {
            Text(
                "Aa",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                stringResource(R.string.reader_text_size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.reader_smaller_text)) },
                leadingIcon = { Icon(Icons.Filled.TextDecrease, contentDescription = null) },
                enabled = fontScale > ReaderFontScale.MINIMUM,
                onClick = { onFontScaleChange(ReaderFontScale.smaller(fontScale)) },
                modifier = Modifier.testTag("reader.text-smaller"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.reader_larger_text)) },
                leadingIcon = { Icon(Icons.Filled.TextIncrease, contentDescription = null) },
                enabled = fontScale < ReaderFontScale.MAXIMUM,
                onClick = { onFontScaleChange(ReaderFontScale.larger(fontScale)) },
                modifier = Modifier.testTag("reader.text-larger"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.reader_default_text_size)) },
                leadingIcon = { Icon(Icons.Filled.FormatSize, contentDescription = null) },
                onClick = { onFontScaleChange(ReaderFontScale.DEFAULT) },
                modifier = Modifier.testTag("reader.text-default"),
            )
            if (onAutoTranslateChange != null) {
                HorizontalDivider()
                LayoutItem(ReaderTextLayout.PAGES, layout, onLayoutChange)
                LayoutItem(ReaderTextLayout.VERTICAL, layout, onLayoutChange)
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_new_words)) },
                    trailingIcon = { Switch(checked = showsNewWords, onCheckedChange = null) },
                    onClick = { onShowsNewWordsChange(!showsNewWords) },
                    modifier = Modifier.testTag("reader.new-words"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_auto_translate)) },
                    trailingIcon = {
                        Switch(
                            checked = autoTranslate,
                            onCheckedChange = null,
                            enabled = layout == ReaderTextLayout.PAGES,
                        )
                    },
                    enabled = layout == ReaderTextLayout.PAGES,
                    onClick = { onAutoTranslateChange(!autoTranslate) },
                    modifier = Modifier.testTag("reader.auto-translate"),
                )
            }
        }
    }
}

@Composable
private fun LayoutItem(value: ReaderTextLayout, selected: ReaderTextLayout, onSelect: (ReaderTextLayout) -> Unit) {
    DropdownMenuItem(
        text = {
            Text(
                stringResource(
                    if (value == ReaderTextLayout.PAGES) R.string.reader_book_pages else R.string.reader_vertical_scrolling,
                ),
            )
        },
        leadingIcon = {
            Icon(
                if (value == ReaderTextLayout.PAGES) Icons.Filled.AutoStories else Icons.AutoMirrored.Filled.Notes,
                contentDescription = null,
            )
        },
        trailingIcon = { if (value == selected) Icon(Icons.Filled.Check, contentDescription = null) },
        onClick = { onSelect(value) },
        modifier = Modifier.testTag("reader.layout.${value.rawValue}"),
    )
}

private const val PERCENT = 100
