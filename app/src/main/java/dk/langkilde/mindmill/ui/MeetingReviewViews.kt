package dk.langkilde.mindmill.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.meeting.MeetingReview
import dk.langkilde.mindmill.meeting.MeetingTranscriptLine
import dk.langkilde.mindmill.remote.jsonOf
import kotlinx.coroutines.launch

/**
 * The review after a meeting: every suggestion the Mac made, each accepted, edited or rejected here, a way to ask it
 * to look again for something it missed, and filing, which creates only what is accepted.
 */
@Composable
fun MeetingReviewSection(meeting: String, review: MeetingReview, onChanged: () -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var local by remember(review) { mutableStateOf(review) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var ask by rememberSaveable { mutableStateOf("") }
    var keepTranscript by rememberSaveable { mutableStateOf(review.keepTranscript) }

    fun call(method: String, vararg params: Pair<String, Any?>, after: () -> Unit = {}) {
        busy = true
        error = null
        scope.launch {
            runCatching { app.call(method, jsonOf("meeting" to meeting, *params)) }
                .onSuccess { after(); onChanged() }
                .onFailure { error = it.message ?: "That didn't work." }
            busy = false
        }
    }

    fun accept(item: String, on: Boolean) {
        local = local.with(item, on)
        call("meeting.review.set", "item" to item, "accept" to on)
    }

    SectionCard("Review") {
        Text(
            "Nothing is saved until you file it, and then only what is ticked. Check the transcript below for anything missed.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        error?.let { NoticeBar(it, Modifier.padding(top = 8.dp), error = true, onDismiss = { error = null }) }
        OutlinedTextField(
            ask, { ask = it }, label = { Text("Missed something?") }, placeholder = { Text("Add what we said about pricing") },
            enabled = !local.looking, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        ChipFlow(Modifier.padding(top = 6.dp)) {
            OutlinedButton(enabled = !busy && !local.looking && ask.isNotBlank(), onClick = {
                call("meeting.review.ask", "text" to ask.trim()) { ask = "" }
            }) { Text("Look again") }
        }
        if (local.looking) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            Text("The Mac is looking again…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        } else local.reply?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
    }

    local.summary?.let { s ->
        SuggestionCard(
            label = "Suggested notes", title = null, text = s.text, accepted = s.accepted, onAccept = { accept(s.id, it) },
            editTitle = false,
            onSave = { _, text -> call("meeting.review.edit", "item" to s.id, "text" to text) },
        )
    }
    if (local.parts.isNotEmpty()) {
        SectionTitle("From the conversation")
        Text(
            "What was said that the notes don't have. Ticked parts are added to the summary; the transcript itself never is.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        local.parts.forEach { p ->
            SuggestionCard(
                label = null, title = p.title, text = p.text, accepted = p.accepted, onAccept = { accept(p.id, it) },
                editTitle = true,
                onSave = { title, text -> call("meeting.review.edit", "item" to p.id, "title" to title, "text" to text) },
            )
        }
    }
    SectionTitle("Suggested entries")
    if (local.proposals.isEmpty()) ListEmptyState("Nothing suggested. Ask the Mac to look again above if something is missing.")
    local.proposals.forEach { p ->
        SuggestionCard(
            label = p.label + if (p.fromTranscript) " · from the transcript" else "", title = p.title,
            text = p.summary, detail = p.reason, accepted = p.accepted, onAccept = { accept(p.id, it) },
            editTitle = true,
            onSave = { title, text -> call("meeting.review.edit", "item" to p.id, "title" to title, "summary" to text) },
        )
    }
    SectionCard {
        SwitchRow("Keep the transcript", keepTranscript, { keepTranscript = it },
            detail = "Kept apart from the notes. Off deletes it when you file.")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        Button(
            enabled = !busy && !local.looking,
            onClick = { call("meeting.file", "keepTranscript" to keepTranscript) },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        ) { Text("File ${local.acceptedCount} accepted") }
    }
}

@Composable
private fun SuggestionCard(
    label: String?,
    title: String?,
    text: String,
    accepted: Boolean,
    onAccept: (Boolean) -> Unit,
    editTitle: Boolean,
    onSave: (String, String) -> Unit,
    detail: String? = null,
) {
    var editing by remember { mutableStateOf(false) }
    var draftTitle by remember(title) { mutableStateOf(title.orEmpty()) }
    var draftText by remember(text) { mutableStateOf(text) }
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
            Checkbox(checked = accepted, onCheckedChange = onAccept)
            Column(Modifier.weight(1f).padding(top = 12.dp)) {
                label?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = cs.primary) }
                if (editing) {
                    if (editTitle) {
                        OutlinedTextField(draftTitle, { draftTitle = it }, label = { Text("Title") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    OutlinedTextField(draftText, { draftText = it }, label = { Text(if (editTitle && label != null) "Summary" else "Text") },
                        minLines = 3, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    ChipFlow(Modifier.padding(top = 4.dp)) {
                        TextButton(onClick = { editing = false; draftTitle = title.orEmpty(); draftText = text }) { Text("Cancel") }
                        Button(onClick = { onSave(draftTitle.trim(), draftText.trim()); editing = false }) { Text("Save") }
                    }
                } else {
                    val dim = if (accepted) cs.onSurface else cs.onSurfaceVariant
                    title?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.titleSmall, color = dim, modifier = Modifier.clickable { onAccept(!accepted) })
                    }
                    if (text.isNotBlank()) Text(markdownish(text), style = MaterialTheme.typography.bodyMedium, color = dim)
                    detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)) }
                    if (!accepted) Text("Left out", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    TextButton(onClick = { editing = true }) { Text("Edit") }
                }
            }
        }
    }
}

/** The transcript, kept apart from the notes: folded until asked for, with a search to find what was said. */
@Composable
fun TranscriptSection(lines: List<MeetingTranscriptLine>) {
    if (lines.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    SectionTitle("Transcript") {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show ${lines.size} lines") }
    }
    if (!open) return
    OutlinedTextField(query, { query = it }, label = { Text("Find in the transcript") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    val shown = MeetingTranscriptLine.filter(lines, query)
    if (shown.isEmpty()) ListEmptyState("No line has “${query.trim()}”.")
    shown.forEach { l ->
        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Text(listOf(l.time, l.speaker).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(l.text, style = MaterialTheme.typography.bodySmall)
        }
    }
}
