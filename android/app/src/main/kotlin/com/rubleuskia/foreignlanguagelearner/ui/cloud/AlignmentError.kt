package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentState
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.presentsError

/**
 * The answer to the last step, or why the status did not load. A full cloud storage comes with the way to free it:
 * the books in the cloud ([onManageStorage]), after which the upload is repeated.
 */
@Composable
internal fun AlignmentError(alignment: CloudAlignmentState, onRefresh: () -> Unit, onManageStorage: () -> Unit) {
    val error = alignment.error ?: alignment.statusError ?: return
    Column(Modifier.presentsError(localizedMessage(alignment.error))) {
        Text(
            localizedMessage(error).orEmpty(),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("alignment.error"),
        )
        if (alignment.storageFull) {
            TextButton(onClick = onManageStorage, modifier = Modifier.testTag("alignment.storage")) {
                Text(stringResource(R.string.manage_cloud_storage))
            }
        }
        // A file or an upload is chosen again above; only the status is asked for here.
        if (alignment.error == null) {
            TextButton(
                onClick = onRefresh,
                enabled = !alignment.working,
                modifier = Modifier.testTag("alignment.refresh"),
            ) { Text(stringResource(R.string.refresh_status)) }
        }
    }
}
