package com.rubleuskia.foreignlanguagelearner.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R

/** [content], which needs the backend, or the request to update an app the backend no longer serves. */
@Composable
fun ServedVersionOnly(viewModel: AppUpdateViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    val required by viewModel.required.collectAsStateWithLifecycle()
    if (required) {
        val uriHandler = LocalUriHandler.current
        val packageName = LocalContext.current.packageName
        UpdateRequiredContent(openStore = { uriHandler.openUri(storeUrl(packageName)) })
    } else {
        content()
    }
}

/** The page of the app in Google Play; the address opens the store app where there is one. */
internal fun storeUrl(packageName: String): String = "https://play.google.com/store/apps/details?id=$packageName"

@Composable
fun UpdateRequiredContent(openStore: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("update.screen"),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(R.string.update_the_app),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.this_version_of_the_app_is_no_longer_supported_update_it_to),
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("update.message"),
        )
        Button(onClick = openStore, modifier = Modifier.testTag("update.open-store")) {
            Text(stringResource(R.string.update))
        }
    }
}
