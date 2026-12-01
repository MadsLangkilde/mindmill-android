package dk.langkilde.mindmill.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PrecisionManufacturing
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dk.langkilde.mindmill.remote.ActionOutcome
import dk.langkilde.mindmill.remote.BuildSource
import dk.langkilde.mindmill.remote.FactoryBoard
import dk.langkilde.mindmill.remote.jsonOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** `factory.board`, again when the factory or a session changes (at most every few seconds) and every minute. */
@Composable
private fun rememberBoard(id: String): Triple<Loaded<FactoryBoard?>, String?, (Boolean) -> Unit> {
    val app = LocalApp.current
    var tick by remember { mutableIntStateOf(0) }
    val force = remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        app.events.filter { it.name == "factory.changed" || it.name == "session.changed" }.conflate().collect {
            tick++
            delay(3_000)
        }
    }
    LaunchedEffect(id) {
        while (true) {
            delay(60_000)
            tick++
        }
    }
    val (state, retry) = rememberLoad(id, trigger = tick) {
        val refresh = force.value
        force.value = false
        val o = app.runAction("factory.board", jsonOf("factory" to id, "refresh" to refresh))
        failure = if (o.ok) null else o.speech.ifBlank { "The Mac couldn't show this factory's board." }
        if (o.ok) FactoryBoard.parse(o.data) else null
    }
    return Triple(state, failure) { pulled ->
        force.value = pulled
        retry()
    }
}

/** One factory as the Mac shows it: what it does now, what's in main, and its board, as lanes or as one list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FactoryBoardScreen(nav: Nav, id: String) {
    val app = LocalApp.current
    val settings by app.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val (state, failure, reload) = rememberBoard(id)
    val board = state.value
    fun run(action: String, params: JsonObject) {
        scope.launch {
            app.runAndReport(action, params)
            reload(false)
        }
    }

    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { reload(true) }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            LoadStatus(state, { reload(true) }, skeletonRows = 4)
            if (state.value == null && !state.loading && failure != null) ErrorState(failure, { reload(true) })
            if (board != null) {
                BoardHeader(board, nav, ::run, onRequeueAll = { run("factory.item.requeue", jsonOf("factory" to board.id, "all" to true)) })
                MainCard(board)
                HowItWorks(board)
                SectionTitle("Board") {
                    Choice("Lanes", !settings.factoryBoardList) { app.updateSettings { it.copy(factoryBoardList = false) } }
                    Box(Modifier.width(8.dp))
                    Choice("List", settings.factoryBoardList) { app.updateSettings { it.copy(factoryBoardList = true) } }
                }
                val open: (FactoryBoard.Card) -> Unit = { c -> nav.go(Screen.FactoryItem(board.id, c.workItem, c.title)) }
                if (settings.factoryBoardList) BoardList(board, open) else BoardLanes(board, open)
            }
        }
    }
}

@Composable
private fun BoardHeader(b: FactoryBoard, nav: Nav, run: (String, JsonObject) -> Unit, onRequeueAll: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text("Yours · runs on ${LocalApp.current.connection.pairedMacName ?: "your Mac"}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
            StatusChip(factoryStatusTitle(b.status), factoryStatus(b.status))
            Text(b.summary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More for ${b.name}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; nav.go(Screen.FactoryEditor(b.id)) })
                DropdownMenuItem(text = { Text("Share…") }, onClick = { menu = false; nav.go(Screen.FactorySharing(b.id, b.name)) })
                DropdownMenuItem(text = { Text("Move all back to Up next…") }, onClick = { menu = false; onRequeueAll() })
                DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; nav.go(Screen.FactoryEditor(b.id, duplicate = true)) })
            }
        }
    }
    val key = jsonOf("factory" to b.id)
    ChipFlow(Modifier.padding(top = 8.dp)) {
        when (b.status) {
            "running" -> {
                OutlinedButton(onClick = { run("factory.pause", key) }) { Text("Pause") }
                OutlinedButton(onClick = { run("factory.stop", key) }) { Text("Stop") }
            }
            "paused" -> {
                Button(onClick = { run("factory.resume", key) }) { Text("Resume") }
                OutlinedButton(onClick = { run("factory.stop", key) }) { Text("Stop") }
            }
            "windingDown" -> Unit
            else -> Button(onClick = { run("factory.start", key) }) { Text("Start") }
        }
    }
}

/** What testing the default branch gives: the answer to "what's in main?". */
@Composable
private fun MainCard(b: FactoryBoard) {
    if (b.main.text.isBlank()) return
    SectionCard("What's in ${b.main.branch}") {
        ChipFlow {
            StatusChip("In ${b.main.branch}: ${b.main.inMain.size}", if (b.main.inMain.isEmpty()) Status.IDLE else Status.DONE)
            if (b.main.waiting.isNotEmpty()) StatusChip("Waiting to merge: ${b.main.waiting.size}", Status.RUNNING)
            if (b.main.branchOnly.isNotEmpty()) StatusChip("Only on a branch: ${b.main.branchOnly.size}", Status.IDLE)
        }
        Text(b.main.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
    }
}

/** The lanes in words, and what happens to the code, for whoever wonders what the factory does. */
@Composable
private fun HowItWorks(b: FactoryBoard) {
    MoreOptions("How this factory works") {
        Column(Modifier.padding(bottom = 4.dp)) {
            Text(
                "It takes work items from Up next, a few at a time, and starts a Claude session on each. ${b.delivers}",
                style = MaterialTheme.typography.bodyMedium,
            )
            b.lanes.forEach { lane ->
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
                    Icon(laneIcon(lane.id), contentDescription = null, tint = laneColor(lane.id), modifier = Modifier.size(18.dp).padding(top = 2.dp))
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(lane.title, style = MaterialTheme.typography.labelLarge)
                        Text(lane.caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** The lanes side by side, like the Mac's board: slide sideways between lanes and down along each. */
@Composable
private fun BoardLanes(b: FactoryBoard, open: (FactoryBoard.Card) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        b.lanes.forEach { lane ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large,
                modifier = Modifier.width(276.dp),
            ) {
                Column(Modifier.padding(10.dp)) { LaneBody(lane, open) }
            }
        }
    }
}

/** The lanes one after another, to scroll only up and down. */
@Composable
internal fun BoardList(b: FactoryBoard, open: (FactoryBoard.Card) -> Unit) {
    b.lanes.forEach { lane ->
        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) { LaneBody(lane, open) }
    }
}

@Composable
private fun LaneBody(lane: FactoryBoard.Lane, open: (FactoryBoard.Card) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(laneIcon(lane.id), contentDescription = null, tint = laneColor(lane.id), modifier = Modifier.size(18.dp))
        Text(lane.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 6.dp).semantics { heading() })
        Text("${lane.count}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp))
    }
    Text(lane.caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp))
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(2.dp).background(laneColor(lane.id).copy(alpha = 0.6f)))
    if (lane.cards.isEmpty()) {
        Text(lane.empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp))
    }
    lane.cards.forEach { c -> BoardCard(c, onClick = { open(c) }) }
    if (lane.more > 0) {
        Text("and ${lane.more} more", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun BoardCard(c: FactoryBoard.Card, onClick: () -> Unit) {
    val needs = c.waits != null
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (needs) 2.dp else 1.dp, if (needs) extras.needsYou.dot else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onClick)
            .semantics { contentDescription = "#${c.workItem} ${c.title}" + if (needs) ", needs you" else "" },
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (c.bug) Icons.Default.BugReport else Icons.Default.Description, contentDescription = if (c.bug) "Bug" else null,
                    tint = if (c.bug) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Text("#${c.workItem}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp).weight(1f))
                if (c.busy) {
                    Box(Modifier.size(8.dp).background(extras.running.dot, CircleShape))
                    Text("Working", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp))
                }
            }
            Text(c.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 4,
                modifier = Modifier.padding(top = 4.dp))
            val line = c.waits?.let { w -> if (w.kind == "blocked") w.title else "Asks: ${w.text}" } ?: c.now
            if (!line.isNullOrBlank()) {
                Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                    color = if (needs) extras.needsYou.content else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
            }
            ChipFlow(Modifier.padding(top = 6.dp)) {
                c.landing?.let { LandingChip(it) }
                if (c.unassigned) InfoChip("Unassigned")
                if (c.continues) InfoChip("Continues it")
                c.strategy?.let { InfoChip(it) }
                if (c.helpers > 0) InfoChip("+${c.helpers} session${if (c.helpers == 1) "" else "s"}")
            }
        }
    }
}

/** Where an item's or a session's code is: in main green, a pull request blue, only on a branch amber, else grey. */
@Composable
fun LandingChip(l: FactoryBoard.Landing, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val colors = when (l.state) {
        "main" -> extras.done
        "pullRequest" -> StatusColors(cs.primaryContainer, cs.onPrimaryContainer, cs.primary)
        "pushed", "local", "mergedElsewhere" -> extras.waiting
        else -> extras.idle
    }
    StatusChip(l.title, colors, modifier)
}

private fun factoryStatus(status: String) = when (status) {
    "running" -> Status.RUNNING
    "paused", "windingDown" -> Status.NEEDS_YOU
    else -> Status.IDLE
}

private fun laneIcon(id: String): ImageVector = when (id) {
    "upNext" -> Icons.Default.Inbox
    "working" -> Icons.Default.PrecisionManufacturing
    FactoryBoard.NEEDS_YOU -> Icons.Default.PanTool
    "review" -> Icons.Default.Visibility
    else -> Icons.Default.CheckCircle
}

@Composable
private fun laneColor(id: String): Color = when (id) {
    "upNext" -> MaterialTheme.colorScheme.primary
    "working" -> extras.running.dot
    FactoryBoard.NEEDS_YOU -> extras.needsYou.dot
    "review" -> MaterialTheme.colorScheme.tertiary
    else -> extras.done.dot
}

/** One item on the board: why it needs you, where its code is and how to try it, and what you can do with it. */
@Composable
fun FactoryItemScreen(nav: Nav, factory: String, workItem: Int) {
    val app = LocalApp.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (state, failure, reload) = rememberBoard(factory)
    val board = state.value
    val card = board?.card(workItem)
    var confirm by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val lock = sendLock()

    fun run(action: String, params: JsonObject, after: (ActionOutcome) -> Unit = {}) {
        busy = true
        scope.launch {
            app.runAndReport(action, params)?.let(after)
            busy = false
            reload(false)
        }
    }
    fun send(session: String, text: String) {
        busy = true
        scope.launch {
            try {
                app.call("session.send", jsonOf("id" to session, "text" to text))
                app.done("Sent.")
            } catch (e: Exception) {
                app.notSent(e)
            }
            busy = false
            reload(false)
        }
    }
    fun openUrl(url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } }

    PullToRefreshBoxCompat(state.refreshing, { reload(true) }) {
        LoadStatus(state, { reload(true) }, skeletonRows = 3)
        if (state.value == null && !state.loading && failure != null) ErrorState(failure, { reload(true) })
        if (board != null && card == null) ListEmptyState("#$workItem isn't on ${board.name}'s board any more.")
        if (board == null || card == null) return@PullToRefreshBoxCompat
        val lane = board.lane(card.lane)
        Text("#${card.workItem} ${card.title}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 6.dp))
        ChipFlow {
            lane?.let { StatusChip(it.title, laneStatus(it.id)) }
            card.landing?.let { LandingChip(it) }
            if (card.bug) InfoChip("Bug")
            card.strategy?.let { InfoChip(it) }
        }
        lane?.let { Text(it.caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))

        card.waits?.let { w -> WaitsCard(w, card, busy, lock.takeIf { w.kind != "question" }, onAnswer = { answer ->
            if (w.kind == "question" && w.question != null) run("factory.answer", jsonOf("question" to w.question, "answer" to answer))
            else card.session?.let { send(it, answer) }
        }, onLetItDecide = w.question?.let { q -> { run("factory.question.skip", jsonOf("question" to q)) } },
            onOpenSession = card.session?.let { s -> { nav.go(Screen.SessionChat(s, card.sessionTitle ?: card.title)) } }) }

        card.landing?.let { l ->
            SectionCard("Where the work is") {
                Text(l.detail, style = MaterialTheme.typography.bodyMedium)
                l.branch?.let { Text("Branch: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)) }
                if (l.unpushed > 0) Text("${l.unpushed} commit${if (l.unpushed == 1) "" else "s"} not pushed yet.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                ChipFlow(Modifier.padding(top = 8.dp)) {
                    if (l.testOwnVersion && card.session != null) {
                        FilledTonalButton(onClick = {
                            app.buildFrom.pick(app.currentScope, BuildSource(card.session, card.sessionTitle ?: card.title, l.branch))
                            nav.go(Screen.Test)
                        }) { Text("Test this version") }
                    }
                    l.prUrl?.let { u -> OutlinedButton(onClick = { openUrl(u) }) { Text("Open pull request #${l.prNumber}") } }
                    if (l.state == "pullRequest" && card.session != null) {
                        TextButton(enabled = lock == null, onClick = { confirm = "merge" }) { Text("Tell it to merge") }
                    }
                }
            }
        }

        SectionCard("What it does") {
            Text(card.now ?: if (card.isTask) "Nothing to report yet." else "Not started: the factory takes it when a place is free.",
                style = MaterialTheme.typography.bodyMedium)
            ChipFlow(Modifier.padding(top = 8.dp)) {
                card.session?.let { s -> OutlinedButton(onClick = { nav.go(Screen.SessionChat(s, card.sessionTitle ?: card.title)) }) { Text("Open session") } }
                card.url?.let { u -> TextButton(onClick = { openUrl(u) }) { Text("Open work item") } }
            }
        }

        ChipFlow(Modifier.padding(top = 8.dp)) {
            if (card.isTask) {
                TextButton(onClick = { run("factory.item.requeue", jsonOf("factory" to factory, "work_items" to listOf(workItem.toString()))) }, enabled = !busy) {
                    Text("Back to Up next")
                }
            }
            else TextButton(onClick = { run("factory.item.skip", jsonOf("factory" to board.id, "work_item" to card.workItem)) }, enabled = !busy) { Text("Skip this run") }
        }
    }

    when (confirm) {
        "merge" -> ConfirmDialog(
            "Merge it into ${card?.landing?.main ?: "main"}?",
            "Its session merges pull request #${card?.landing?.prNumber} with the repository's merge policy, if nothing blocks it, and tells you how it went.",
            "Merge",
            destructive = false,
            onConfirm = {
                val c = card ?: return@ConfirmDialog
                c.session?.let { s ->
                    send(s, "I approve pull request #${c.landing?.prNumber}: merge it into ${c.landing?.main ?: "main"} now with the repo's merge policy, if nothing blocks it. Then tell me in one line how it went.")
                }
            },
            onDismiss = { confirm = null },
        )
    }
}

@Composable
private fun WaitsCard(
    w: FactoryBoard.Waits,
    card: FactoryBoard.Card,
    busy: Boolean,
    /** Why an answer to its session can't be sent now (a usage limit); null when it can. */
    lock: String?,
    onAnswer: (String) -> Unit,
    onLetItDecide: (() -> Unit)?,
    onOpenSession: (() -> Unit)?,
) {
    var answer by rememberSaveable(card.workItem, w.text) { mutableStateOf("") }
    Surface(
        color = extras.needsYou.container, contentColor = extras.needsYou.content, shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Needs you: ${w.title.lowercase()}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(w.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            if (w.kind == "blocked") {
                onOpenSession?.let { Button(onClick = it, modifier = Modifier.padding(top = 8.dp)) { Text("Open the session") } }
                return@Column
            }
            if (w.options.isNotEmpty()) {
                Column(Modifier.padding(top = 8.dp)) {
                    w.options.forEach { o ->
                        OutlinedButton(onClick = { onAnswer(o) }, enabled = !busy && lock == null, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) { Text(o) }
                    }
                }
            }
            lock?.let { LimitLine(it, Modifier.padding(top = 6.dp)) }
            OutlinedTextField(answer, { answer = it }, label = { Text("Your answer") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), minLines = 2)
            ChipFlow(Modifier.padding(top = 6.dp)) {
                Button(onClick = { onAnswer(answer.trim()); answer = "" }, enabled = !busy && lock == null && answer.isNotBlank()) { Text("Answer") }
                onLetItDecide?.let { TextButton(onClick = it, enabled = !busy) { Text("Let it decide") } }
                onOpenSession?.let { TextButton(onClick = it) { Text("Open session") } }
            }
        }
    }
}

private fun laneStatus(id: String) = when (id) {
    "working" -> Status.RUNNING
    FactoryBoard.NEEDS_YOU -> Status.NEEDS_YOU
    "done" -> Status.DONE
    else -> Status.IDLE
}

/** A scrolling column that refreshes when pulled down. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullToRefreshBoxCompat(refreshing: Boolean, onRefresh: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), content = content)
    }
}
