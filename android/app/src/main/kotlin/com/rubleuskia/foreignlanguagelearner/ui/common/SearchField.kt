package com.rubleuskia.foreignlanguagelearner.ui.common

import android.text.InputType
import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource

/**
 * The search field of the library, the catalog and the dictionary. The keyboard knows the words of the phone's
 * languages, not Polish titles and names, so it must not correct what is typed.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SearchField(
    text: String,
    onTextChange: (String) -> Unit,
    @StringRes placeholder: Int,
    modifier: Modifier = Modifier,
) {
    val field = rememberFieldText(text, onTextChange)
    InterceptPlatformTextInput(withoutSuggestions) {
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
}

/** Without the auto-correct flag Gboard still replaces a word at a space; Compose has no option for this flag. */
@OptIn(ExperimentalComposeUiApi::class)
private val withoutSuggestions = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod(
        PlatformTextInputMethodRequest { attributes ->
            request.createInputConnection(attributes).also {
                attributes.inputType = attributes.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
        },
    )
}
