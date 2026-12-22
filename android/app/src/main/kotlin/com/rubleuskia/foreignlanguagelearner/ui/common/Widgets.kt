package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import androidx.compose.foundation.layout.fillMaxWidth as fillWidth

/** A 3 dp accent line (`BookProgressBar` on iOS). */
@Composable
fun BookProgressBar(value: Double, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val fraction = if (value.isFinite()) value.coerceIn(0.0, 1.0).toFloat() else 0f
    Box(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clearAndSetSemantics { },
    ) {
        Box(Modifier.fillWidth(fraction).height(3.dp).background(color, CircleShape))
    }
}

/** A labelled count over a share bar (`BookStatisticBar` on iOS). */
@Composable
fun BookStatisticBar(title: String, count: Int, total: Int, color: Color, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(count.toString(), style = MaterialTheme.typography.bodyMedium)
        }
        BookProgressBar(if (total > 0) count.toDouble() / total else 0.0, Modifier.padding(top = 7.dp), color)
    }
}

/** A one-button alert with an OK action, the `.alert(title) { OK }` idiom of the iOS screens. */
@Composable
fun MessageAlert(title: String, message: String?, onDismiss: () -> Unit) {
    if (message == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

@Composable
fun InlineProgress(label: String, modifier: Modifier = Modifier) {
    Row(modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.height(20.dp).padding(end = 12.dp), strokeWidth = 2.dp)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun PrimaryAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth()) { Text(label) }
}
