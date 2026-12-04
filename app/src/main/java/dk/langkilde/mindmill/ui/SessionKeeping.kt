package dk.langkilde.mindmill.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Above a session's messages: whether it is kept. Until the user chooses, Save session or Incognito; while incognito,
 * a quiet line saying so, with Save instead (`session.keeping`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeepSessionBar(keeping: String?, onChoose: (String) -> Unit) {
    if (keeping != "undecided" && keeping != "incognito") return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
        Text(
            if (keeping == "undecided") "Not saved yet. Save it to keep it with your sessions, or go incognito: nothing of it is kept, and archiving deletes it."
            else "Incognito: this session isn't saved and nothing from it goes into the knowledge base. Archive it to delete it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
        )
        FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (keeping == "undecided") {
                Button(onClick = { onChoose("saved") }) { Text("Save session") }
                OutlinedButton(onClick = { onChoose("incognito") }) { Text("Incognito") }
            } else {
                OutlinedButton(onClick = { onChoose("saved") }) { Text("Save instead") }
            }
        }
        HorizontalDivider()
    }
}
