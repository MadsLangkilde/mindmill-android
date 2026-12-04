package dk.langkilde.mindmill.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.remote.PROutcome
import dk.langkilde.mindmill.remote.bool
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.string
import dk.langkilde.mindmill.remote.userMessage
import kotlinx.coroutines.launch

/**
 * A Build session whose pull request merged or closed: says so and offers Archive, Keep, and Archive and Clean Up
 * for the user's own pull request merged into main. Once answered it shows what the Mac did instead.
 */
@Composable
fun PROutcomeCard(sessionId: String, o: PROutcome, modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var working by remember(sessionId, o.number) { mutableStateOf<String?>(null) }
    var done by remember(sessionId, o.number) { mutableStateOf<String?>(null) }
    var problem by remember(sessionId, o.number) { mutableStateOf<String?>(null) }
    if (!o.asks && done == null) return

    fun answer(a: String) {
        working = a
        problem = null
        scope.launch {
            try {
                val r = app.call("session.prAnswer", jsonOf("id" to sessionId, "answer" to a), timeoutMs = 120_000)
                if (r.bool("archived") == true) SessionArchive.overrides[sessionId] = true
                done = r.string("text")?.takeIf { it.isNotBlank() } ?: if (a == PROutcome.KEEP) "Kept." else "Archived."
            } catch (e: Exception) {
                problem = e.userMessage()
            }
            working = null
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(o.text.ifBlank { "Pull request #${o.number} is ${if (o.merged) "merged" else "closed"}." },
                style = MaterialTheme.typography.titleSmall)
            val result = done
            if (result != null) {
                Text(result, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            Text(listOf(o.question, o.detail).filter { it.isNotBlank() }.joinToString(" "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val busy = working != null
            ChipFlow {
                OutlinedButton(onClick = { answer(PROutcome.KEEP) }, enabled = !busy) { Text("Keep") }
                if (o.cleanUp) {
                    OutlinedButton(onClick = { answer(PROutcome.ARCHIVE) }, enabled = !busy) {
                        Text(if (working == PROutcome.ARCHIVE) "Archiving…" else "Archive")
                    }
                    Button(onClick = { answer(PROutcome.CLEAN_UP) }, enabled = !busy) {
                        Text(if (working == PROutcome.CLEAN_UP) "Cleaning up…" else "Archive and clean up")
                    }
                } else {
                    Button(onClick = { answer(PROutcome.ARCHIVE) }, enabled = !busy) {
                        Text(if (working == PROutcome.ARCHIVE) "Archiving…" else "Archive")
                    }
                }
            }
        }
    }
}
