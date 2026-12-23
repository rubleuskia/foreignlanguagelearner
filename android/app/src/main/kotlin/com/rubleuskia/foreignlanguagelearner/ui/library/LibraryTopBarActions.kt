package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.Route

/**
 * The trailing toolbar of the Library tab: built-in library, backup, add menu (Settings is the shell's). The add
 * menu follows the iOS `Menu`: "Add book", "Cloud alignment", "YouTube video", open to everyone (the alignment
 * screen itself asks for the account); Android keeps the legacy "Add material" between the first two.
 */
@Composable
fun LibraryTopBarActions(navController: NavController) {
    IconButton(
        onClick = { navController.navigate(Route.BuiltinLibrary()) },
        modifier = Modifier.testTag("library.builtin"),
    ) {
        Icon(Icons.Filled.LibraryBooks, contentDescription = stringResource(R.string.built_in_library))
    }
    BackupMenu()
    var adding by remember { mutableStateOf(false) }
    IconButton(onClick = { adding = true }, modifier = Modifier.testTag("library.add-menu")) {
        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_material))
    }
    DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
        DropdownMenuItem(
            text = { androidx.compose.material3.Text(stringResource(R.string.add_book)) },
            leadingIcon = { Icon(Icons.Filled.MenuBook, contentDescription = null) },
            onClick = {
                adding = false
                navController.navigate(Route.ImportWizard())
            },
            modifier = Modifier.testTag("library.add-book"),
        )
        DropdownMenuItem(
            text = { androidx.compose.material3.Text(stringResource(R.string.add_material)) },
            leadingIcon = { Icon(Icons.Filled.Headphones, contentDescription = null) },
            onClick = {
                adding = false
                navController.navigate(Route.LegacyImport)
            },
            modifier = Modifier.testTag("library.add-material"),
        )
        DropdownMenuItem(
            text = { androidx.compose.material3.Text(stringResource(R.string.cloud_alignment)) },
            leadingIcon = { Icon(Icons.Filled.Cloud, contentDescription = null) },
            onClick = {
                adding = false
                navController.navigate(Route.CloudAlignment)
            },
            modifier = Modifier.testTag("library.cloud-alignment"),
        )
        DropdownMenuItem(
            text = { androidx.compose.material3.Text(stringResource(R.string.youtube_video)) },
            leadingIcon = { Icon(Icons.Filled.PlayCircleOutline, contentDescription = null) },
            onClick = {
                adding = false
                navController.navigate(Route.YouTubeImport())
            },
            modifier = Modifier.testTag("library.youtube"),
        )
    }
}
