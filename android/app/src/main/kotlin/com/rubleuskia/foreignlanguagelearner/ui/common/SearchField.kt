package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

/**
 * The search field of the library, the catalog and the dictionary. The keyboard knows the words of the phone's
 * languages, not Polish titles and names, so it must not correct what is typed.
 */
@Composable
fun SearchField(
    text: String,
    onTextChange: (String) -> Unit,
    @StringRes placeholder: Int,
    modifier: Modifier = Modifier,
) {
    val field = rememberFieldText(text, onTextChange)
    OutlinedTextField(
        value = field.text,
        onValueChange = field::edit,
        placeholder = { Text(stringResource(placeholder)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = modifier,
    )
}
