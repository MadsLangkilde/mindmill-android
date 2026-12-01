package dk.langkilde.mindmill.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.remote.TimeText
import dk.langkilde.mindmill.remote.Usage

/** Under the top bar of every screen while a usage limit is reached, in the layout: which limit, and until when. */
@Composable
fun LimitBanner(modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val usage by app.usage.collectAsState()
    val u = usage?.takeIf { it.limited } ?: return
    val (title, rest) = u.banner() ?: ("${u.brain}'s limit is reached" to "")
    val c = extras.waiting
    Surface(color = c.container, contentColor = c.content, shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.HourglassTop, contentDescription = null, tint = c.dot, modifier = Modifier.padding(end = 10.dp).size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                if (rest.isNotBlank()) Text(rest, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** A usage limit in a line, in amber with an hourglass: where it stopped a session, or why the message box waits. */
@Composable
fun LimitLine(text: String, modifier: Modifier = Modifier) {
    val c = extras.waiting
    Surface(color = c.container, contentColor = c.content, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.HourglassTop, contentDescription = null, tint = c.dot, modifier = Modifier.size(18.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 8.dp))
        }
    }
}

/** Why nothing can be sent right now, for the line above a message box; null while sending works. */
@Composable
fun sendLock(): String? {
    val app = LocalApp.current
    val usage by app.usage.collectAsState()
    return usage?.lockLine()
}

/** Each limit window's title, how full it is, and when it resets; then when that was reported. */
@Composable
fun UsageSummary(u: Usage, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (u.windows.isEmpty()) {
            Text("Nothing reported yet: it shows after ${u.brain}'s next turn in any session.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            return@Column
        }
        u.windows.forEach { w -> UsageWindowRow(w) }
        u.checked?.let {
            Text("As reported at ${TimeText.at(it)}.", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun UsageWindowRow(w: Usage.Window) {
    val cs = MaterialTheme.colorScheme
    val tone = if (w.nearlyFull) extras.waiting.dot else cs.primary
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(w.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(w.percent?.let { "$it%" } ?: "–", style = MaterialTheme.typography.labelLarge,
                color = if (w.nearlyFull) tone else cs.onSurface, modifier = Modifier.padding(start = 8.dp))
        }
        LinearProgressIndicator(
            progress = { ((w.percent ?: 0) / 100f).coerceIn(0f, 1f) }, color = tone,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        w.resetsAt?.let {
            Text("Resets ${TimeText.at(it)}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp))
        }
    }
}
