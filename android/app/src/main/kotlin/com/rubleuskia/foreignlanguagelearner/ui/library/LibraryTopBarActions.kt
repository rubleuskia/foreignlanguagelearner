package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.premium.rememberOwnBookEntry

/**
 * The trailing toolbar of the Library tab: built-in library, backup, add menu (Settings is the shell's). The add
 * menu is the iOS `Menu`: "Audio and text" (cloud synchronization), "Add book", both part of Premium. The legacy
 * SRT / VTT import is reached from the wizard.
 */
@Composable
fun LibraryTopBarActions(navController: NavController) {
    val ownBooks = rememberOwnBookEntry(navController)
    IconButton(
        onClick = { navController.openPage(Route.BuiltinLibrary()) },
        modifier = Modifier.testTag("library.builtin"),
    ) {
        Icon(Icons.Filled.LibraryBooks, contentDescription = stringResource(R.string.built_in_library))
    }
    BackupMenu()
    var adding by remember { mutableStateOf(false) }
    // A menu opens at its parent: the box makes that the button.
    Box {
        IconButton(onClick = { adding = true }, modifier = Modifier.testTag("library.add-menu")) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_material))
        }
        DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.audio_and_text)) },
                leadingIcon = { Icon(Icons.Filled.Subtitles, contentDescription = null) },
                onClick = {
                    adding = false
                    ownBooks.open(Route.CloudAlignment)
                },
                modifier = Modifier.testTag("library.cloud-alignment"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.add_book)) },
                leadingIcon = { Icon(Icons.Filled.MenuBook, contentDescription = null) },
                onClick = {
                    adding = false
                    ownBooks.open(Route.ImportWizard())
                },
                modifier = Modifier.testTag("library.add-book"),
            )
        }
    }
}
