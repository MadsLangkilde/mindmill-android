package dk.langkilde.mindmill.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PrecisionManufacturing
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.remote.ChatItem
import dk.langkilde.mindmill.remote.ChatRow
import dk.langkilde.mindmill.remote.ChatRows
import dk.langkilde.mindmill.remote.ChoiceOption
import dk.langkilde.mindmill.remote.ConnectionState
import dk.langkilde.mindmill.remote.ReplyPart
import dk.langkilde.mindmill.remote.ReplyParts
import dk.langkilde.mindmill.remote.SkillInfo
import dk.langkilde.mindmill.remote.SlashSkills
import dk.langkilde.mindmill.remote.ToolSteps
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.text
import dk.langkilde.mindmill.remote.userMessage
import dk.langkilde.mindmill.voice.ContinuousRecognizer
import dk.langkilde.mindmill.voice.LiveChat
import dk.langkilde.mindmill.voice.VoiceConfig
import dk.langkilde.mindmill.voice.VoiceUi
import dk.langkilde.mindmill.voice.VoiceConversation
import dk.langkilde.mindmill.voice.LivePhase
import dk.langkilde.mindmill.voice.LiveUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/** Speech to text for a text field: one utterance at a time, on the phone. */
class Dictation {
    var listening by mutableStateOf(false)
        internal set
    var partial by mutableStateOf("")
        internal set
    internal var startFn: () -> Unit = {}
    internal var stopFn: () -> Unit = {}
    fun toggle() = if (listening) stopFn() else startFn()
}

@Composable
fun rememberDictation(onText: (String) -> Unit): Dictation {
    val app = LocalApp.current
    val context = LocalContext.current
    val d = remember { Dictation() }
    val recognizer = remember {
        ContinuousRecognizer(context, object : ContinuousRecognizer.Listener {
            override fun onPartial(text: String) { d.partial = text }
            override fun onFinal(text: String) {
                d.partial = ""
                if (text.isNotBlank()) onText(text)
                d.stopFn()
            }
            override fun onProblem(message: String) {
                d.listening = false
                d.partial = ""
                app.done(message, error = true)
            }
        })
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { d.listening = true; recognizer.start(Locale.getDefault()) } else app.done("Mindmill needs the microphone for dictation.", error = true)
    }
    d.startFn = {
        when {
            app.voice.ui.value.active || app.liveChat.active -> app.done("End the conversation first: both need the microphone.", error = true)
            app.meeting.isLive -> app.done("A meeting is recording on the phone: it has the microphone.", error = true)
            context.hasPermission(Manifest.permission.RECORD_AUDIO) -> { d.listening = true; recognizer.start(Locale.getDefault()) }
            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    d.stopFn = { d.listening = false; d.partial = ""; recognizer.stop() }
    DisposableEffect(Unit) { onDispose { recognizer.release() } }
    return d
}

/**
 * Starts live chat once the phone may use the microphone (and show the notification that keeps it going with the
 * screen off). Not while a voice conversation or a meeting on the phone has the microphone.
 */
@Composable
fun rememberLiveStarter(): (() -> Unit) -> Unit {
    val app = LocalApp.current
    val context = LocalContext.current
    val settings by app.settings.collectAsState()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) pending?.invoke()
        else app.done("Mindmill needs the microphone to talk live.", error = true)
        pending = null
    }
    return { start ->
        when {
            app.meeting.isLive -> app.done("A meeting is recording on the phone. Stop it first: both need the microphone.", error = true)
            app.voice.ui.value.active -> app.done("End the voice conversation first: both need the microphone.", error = true)
            else -> {
                val wanted = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    if (Build.VERSION.SDK_INT >= 31 && settings.routeToHeadset) add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (wanted.all { context.hasPermission(it) }) start() else {
                    pending = start
                    permissions.launch(wanted.toTypedArray())
                }
            }
        }
    }
}

/** Where the message box's slash list comes from: a session's skills, or (no session yet) a scope's. */
data class SlashSource(val session: String?, val scope: String?)

/** The skills for [source] (`skills.list`, cached in the app), loaded once a slash is typed and again on `skills.changed`. */
@Composable
private fun rememberSlashSkills(source: SlashSource?, wanted: Boolean): List<SkillInfo> {
    val app = LocalApp.current
    val version by app.skillsVersion.collectAsState()
    var skills by remember(source) { mutableStateOf(emptyList<SkillInfo>()) }
    LaunchedEffect(source, version, wanted) {
        if (source != null && wanted) skills = runCatching { app.skillsFor(source.session, source.scope) }.getOrDefault(emptyList())
    }
    return skills
}

/**
 * The one message box of every session and of a new one. Empty, its button starts live chat (talking, with the reply
 * read aloud); with text, it sends. While live chat runs here the button ends it. Typing `/` lists the skills of
 * [slash] above it, in the layout; picking one puts its command in the box. While a usage limit is reached nothing
 * can be sent: what is typed stays, and a line above the box says until when. [giveBack] is a message that wasn't
 * sent, put back in the box (then [onGivenBack]).
 */
@Composable
fun Composer(
    onSend: (String) -> Unit,
    liveHere: Boolean,
    onLive: () -> Unit,
    onEndLive: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    draftKey: String = "",
    slash: SlashSource? = null,
    giveBack: String? = null,
    onGivenBack: () -> Unit = {},
) {
    var draft by rememberSaveable(draftKey, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    LaunchedEffect(giveBack) {
        val back = giveBack ?: return@LaunchedEffect
        val text = if (draft.text.isBlank()) back else back + "\n" + draft.text
        draft = TextFieldValue(text, TextRange(text.length))
        onGivenBack()
    }
    val lock = sendLock()
    val query = SlashSkills.query(draft.text)
    val skills = rememberSlashSkills(slash, wanted = query != null)
    val matches = remember(skills, query) { if (query == null) emptyList() else SlashSkills.matches(skills, query) }
    Column(modifier.fillMaxWidth()) {
        if (matches.isNotEmpty()) {
            SlashList(matches) { s ->
                val text = SlashSkills.insert(s)
                draft = TextFieldValue(text, TextRange(text.length))
            }
        }
        lock?.let { LimitLine(it, Modifier.padding(top = 4.dp)) }
        ComposerRow(draft, { draft = it }, placeholder, onSend, liveHere, onLive, onEndLive, locked = lock != null)
    }
}

@Composable
private fun ComposerRow(
    draft: TextFieldValue,
    setDraft: (TextFieldValue) -> Unit,
    placeholder: String,
    onSend: (String) -> Unit,
    liveHere: Boolean,
    onLive: () -> Unit,
    onEndLive: () -> Unit,
    locked: Boolean,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            draft, setDraft, placeholder = { Text(placeholder) },
            modifier = Modifier.weight(1f), maxLines = 6, shape = RoundedCornerShape(20.dp),
        )
        Box(Modifier.padding(start = 6.dp)) {
            when {
                draft.text.isNotBlank() -> FilledIconButton(enabled = !locked, onClick = {
                    val text = draft.text.trim()
                    setDraft(TextFieldValue(""))
                    onSend(text)
                }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") }
                liveHere -> FilledIconButton(
                    onClick = onEndLive,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Icon(Icons.Default.Stop, contentDescription = "End live chat") }
                else -> FilledTonalIconButton(enabled = !locked, onClick = onLive) { Icon(Icons.Default.GraphicEq, contentDescription = "Talk live") }
            }
        }
    }
}

/** The skills matching what follows the slash, right above the message box: it scrolls, and never covers the box. */
@Composable
private fun SlashList(skills: List<SkillInfo>, onPick: (SkillInfo) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightAtMost(0.4f)) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 232.dp)) {
            items(skills, key = { it.command }) { s ->
                Column(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Use ${s.command}") { onPick(s) }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.command, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        Text(s.sourceLabel, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                    }
                    if (s.description.isNotBlank()) {
                        Text(s.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

/**
 * Live chat inside the conversation: what is heard so far shows as the next message of yours, with "Listening…";
 * once sent it is in the chat like a typed message. While the session works or a reply is read out, a quiet line
 * says how to stop it. A problem shows as a notice. Ending live chat is the message box's stop button.
 */
@Composable
fun LiveTurn(live: LiveChat, ui: LiveUi) {
    val cs = MaterialTheme.colorScheme
    val heard = listOf(ui.draft, ui.partial).filter { it.isNotBlank() }.joinToString(" ")
    Column(Modifier.fillMaxWidth()) {
        ui.notice?.let { NoticeBar(it, Modifier.padding(bottom = 4.dp), error = true, onDismiss = { live.dismissNotice() }) }
        when {
            heard.isNotEmpty() -> Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(1f, 0f)) {
                Surface(color = cs.primaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 40.dp)) {
                    Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 2.dp)) {
                        Text(heard, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                        ChipFlow {
                            LiveLabel(if (ui.partial.isBlank()) "Sends when you pause" else "Listening…", cs.onPrimaryContainer)
                            TextButton(onClick = { live.sendHeard() }) { Text("Send now") }
                            if (ui.draft.isNotEmpty()) TextButton(onClick = { live.clearHeard() }) { Text("Clear") }
                        }
                    }
                }
            }
            ui.phase == LivePhase.SPEAKING -> LiveLine("Reading the reply. Talk to interrupt.", "Stop reading") { live.stopSpeaking() }
            ui.phase == LivePhase.PAUSED -> LiveLine("Paused while another app has the audio.", "Resume") { live.resume() }
            ui.working -> LiveLine("It's working. Say “stop” to stop it; what else you say waits until it's done.", "Stop") { live.stopWork() }
            ui.phase == LivePhase.LISTENING -> Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(1f, 0f)) {
                LiveLabel("Listening… · ${VoiceConfig.ON_PHONE}", cs.primary)
            }
            else -> LiveLine("Starting…")
        }
    }
}

/**
 * Live voice in the session through the Mac's voice API: only what is being said right now, since the Mac writes
 * what was said into the session's transcript. What the voice model hears shows as your next message with
 * "Listening…", what it says as its reply so far, then a line for the state. With [showSaid] (no session yet, or a
 * Mac that doesn't write live voice into the transcript) what was said shows here too.
 */
@Composable
fun ApiLiveTurn(voice: VoiceConversation, ui: VoiceUi, showSaid: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ui.notice?.let { NoticeBar(it, error = true, onDismiss = { voice.dismissNotice() }) }
        if (showSaid) {
            ui.bubbles.filter { it.final && (it.role == "user" || it.role.startsWith("assistant")) }.forEach { b ->
                ChatBubble(if (b.role == "user") "user" else "assistant", b.text)
            }
        }
        if (ui.starting) {
            LiveLine("Starting ${ui.engineLabel.takeIf { it.isNotBlank() } ?: "the voice"}…")
            return@Column
        }
        val phase = ui.phase.lowercase()
        val speaking = ui.speaking
        speaking?.let { ChatBubble("assistant", it, label = "Speaking…") }
        if (ui.partial.isNotBlank()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(1f, 0f)) {
                Surface(color = cs.primaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 40.dp)) {
                    Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 2.dp)) {
                        Text(ui.partial, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                        LiveLabel("Listening…", cs.onPrimaryContainer)
                    }
                }
            }
        }
        when {
            ui.paused -> LiveLine("Paused while another app has the audio.")
            phase.startsWith("speaking") || speaking != null -> LiveLine("Speaking. Talk to interrupt.", "Stop") { voice.stopSpeaking() }
            phase.startsWith("thinking") -> LiveLine("Thinking…")
            ui.partial.isBlank() -> Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(1f, 0f)) {
                LiveLabel("Listening… · ${ui.engineLabel}", cs.primary)
            }
        }
    }
}

@Composable
private fun LiveLabel(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 40.dp).padding(end = 8.dp)) {
        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun LiveLine(text: String, action: String? = null, onAction: () -> Unit = {}) {
    ChipFlow(Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.heightIn(min = 40.dp).wrapContentHeight(Alignment.CenterVertically))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/**
 * One session's chat: loads with `session.get`, follows `session.changed`, and sends with `session.send`, on the
 * transcript it shares with live chat ([dk.langkilde.mindmill.voice.LiveChat.chats]). The steps Claude takes fold into
 * one row between messages; messages from others than the user (another session, Mindmill, a factory, live voice)
 * show on the left with who sent them; the last reply's options are buttons while the session waits; a refused tool
 * can be allowed here; messages that wait for the turn under way are counted above the message box. [header] goes
 * above the messages (inside the list, so it scrolls away), with the session as the Mac last described it.
 */
@Composable
fun ChatPane(
    id: String,
    emptyText: String,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    onTitle: (String) -> Unit = {},
    header: @Composable ColumnScope.(session: SessionInfo?) -> Unit = {},
) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val conn by app.connection.state.collectAsState()
    val live by app.liveChat.ui.collectAsState()
    val startLive = rememberLiveStarter()
    val chats = app.liveChat.chats
    val chat = remember(id) { chats.acquire(id) }
    DisposableEffect(chat) { onDispose { chats.release(chat.id) } }
    val version by chat.version.collectAsState()
    val log = chat.log
    var giveBack by remember(id) { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    fun send(text: String) {
        scope.launch {
            try {
                chat.send(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                giveBack = text
                app.notSent(e)
            }
        }
    }

    fun resend(key: Long) {
        scope.launch {
            try {
                chat.resend(key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.notSent(e)
            }
        }
    }

    LaunchedEffect(id, conn is ConnectionState.Connected) { if (conn is ConnectionState.Connected) chat.fetch() }
    LaunchedEffect(id) {
        app.events.collect { e ->
            if (e.name == "session.changed" && e.data.text("id") == id) chat.fetch()
        }
    }
    LaunchedEffect(chat, version) { log.title?.let(onTitle) }
    val items = remember(chat, version) { log.items }
    val session = remember(chat, version) { log.session?.let(SessionInfo::parse) }
    val locked = sendLock() != null
    val rows = remember(chat, version) { ChatRows.group(items) }
    val suggestions = remember(chat, version) { log.suggestions }
    val active = remember(chat, version) { ReplyParts.activeIndex(items, log.busy) }
    val busy = remember(chat, version) { log.busy }
    val queued = remember(chat, version) { log.queued }
    val voiceWritten = app.connection.hello?.writesLiveVoice == true ||
        remember(chat, version) { items.any { it.spoken || it.from?.kind == "voice" } }
    val loaded = chat.loaded
    val problem = chat.problem
    val lastIsSteps = rows.lastOrNull() is ChatRow.Steps
    // Opening a session lands at the end at once; only what arrives afterwards glides into view.
    var shownCount by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(items.size, busy) {
        if (items.isEmpty()) return@LaunchedEffect
        // The list may not have laid the new rows out yet; past the end lands on the last one.
        val last = maxOf(listState.layoutInfo.totalItemsCount - 1, rows.size + 8)
        if (shownCount == 0 || items.size - shownCount > 2) listState.scrollToItem(last)
        else listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
        shownCount = items.size
    }
    val voiceUi by app.voice.ui.collectAsState()
    val apiHere = (voiceUi.active || voiceUi.starting) && voiceUi.session == id
    val liveHere = (live.active && live.session == id) || apiHere
    val liveHeard = live.draft.isNotEmpty() || live.partial.isNotEmpty() || voiceUi.partial.isNotEmpty()
    LaunchedEffect(liveHere, liveHeard, live.phase, voiceUi.phase) {
        if (liveHere) listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
    }

    val keeping = remember(version) { log.session.text("keeping") }

    Column(modifier.fillMaxSize()) {
        KeepSessionBar(keeping) { k ->
            scope.launch {
                try {
                    app.call("session.keeping", jsonOf("id" to id, "keeping" to k))
                    chat.fetch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.done(e.userMessage(), error = true)
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "head") { Column(Modifier.fillMaxWidth()) { header(session) } }
            if (!loaded) item(key = "loading") { SkeletonRows(3) }
            else if (items.isEmpty()) item(key = "empty") { ListEmptyState(emptyText) }
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is ChatRow.Steps -> StepsRow(row, running = busy && row == rows.last())
                    is ChatRow.Message -> {
                        val item = row.item
                        when {
                            item.local -> PhoneNote(item.text)
                            item.from != null -> SenderMessage(item)
                            item.role == "assistant" -> AssistantMessage(item.text, if (row.index == active && !locked) ::send else null)
                            item.role == "status" -> QuietLine(item.text)
                            item.role == "limit" -> LimitLine(item.text)
                            item.role == "user" -> UserMessage(item, onResend = ::resend, onDiscard = chat::discard)
                            else -> ChatBubble(item)
                        }
                    }
                }
            }
            if (suggestions.isNotEmpty()) {
                item(key = "suggestions") { SuggestionCards(suggestions, onChanged = { scope.launch { chat.fetch() } }) }
            }
            if (apiHere) item(key = "live") { ApiLiveTurn(app.voice, voiceUi, showSaid = !voiceWritten) }
            else if (liveHere) item(key = "live") { LiveTurn(app.liveChat, live) }
            if (busy && !lastIsSteps) {
                item(key = "working") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Working…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        problem?.let { ErrorState(it, onRetry = { scope.launch { chat.fetch() } }, compact = true) }
        if (log.state == "blocked" && !busy) PermissionCard(id, log.denials)
        if (queued > 0) QueuedLine(queued)
        Composer(
            placeholder = placeholder, draftKey = id, slash = SlashSource(id, null),
            onSend = ::send,
            liveHere = liveHere,
            onLive = { startLive { app.startLive(id) } },
            onEndLive = { app.endLive() },
            giveBack = giveBack,
            onGivenBack = { giveBack = null },
        )
    }
}

/** Claude was refused a tool and waits: what it wanted, and Allow for this session (the `session.allow` action). */
@Composable
private fun PermissionCard(session: String, denials: List<String>) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var busy by remember(session, denials) { mutableStateOf(false) }
    val brain = app.connection.hello?.brain ?: "Claude"
    val colors = statusColors(Status.NEEDS_YOU)
    Surface(
        color = colors.container, contentColor = colors.content, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PanTool, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    if (denials.isEmpty()) "$brain needs your permission to go on." else "$brain wasn't allowed to run:",
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp),
                )
            }
            denials.forEach { d ->
                Text(d, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            ChipFlow(Modifier.padding(top = 6.dp)) {
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        app.runAndReport("session.allow", jsonOf("id" to session))
                        busy = false
                    }
                }) { Text("Allow for this session") }
            }
        }
    }
}

/** The steps Claude took between two messages, in one line (the latest and how many); open it to see them all. */
@Composable
private fun StepsRow(steps: ChatRow.Steps, running: Boolean) {
    var open by rememberSaveable(steps.key) { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val count = if (steps.count == 1) "1 step" else "${steps.count} steps"
    Surface(color = cs.surfaceContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .clickable(onClickLabel = if (open) "Hide the steps" else "Show the steps", role = Role.Button) { open = !open }
                    .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Build, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(if (running) "Working… · $count" else count, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    if (!open) Text(steps.latest, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FoldChevron(open, tint = cs.onSurfaceVariant)
            }
            if (open) {
                Column(Modifier.padding(start = 38.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.items.forEach { item ->
                        val step = ToolSteps.step(item)
                        Text(step.title, style = MaterialTheme.typography.bodySmall)
                        step.code?.let { code ->
                            Surface(color = cs.surfaceContainerHighest, shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                SelectionContainer {
                                    Text(code, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 8,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A note from the app in the transcript (stopped, cancelled), quietly. */
@Composable
private fun QuietLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp))
}

/** What live chat said on the phone besides the replies ("Got it…", "Stopped."), quietly; the Mac doesn't have it. */
@Composable
private fun PhoneNote(text: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.PhoneAndroid, contentDescription = "Said by the phone", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = 6.dp))
    }
}

/** How many messages wait for the turn under way, above the message box. */
@Composable
private fun QueuedLine(count: Int) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.HourglassTop, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
        Text(
            if (count == 1) "1 waiting: it gets to it when it's done" else "$count waiting: it gets to them when it's done",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = 6.dp),
        )
    }
}

/** A message of the user's, on the right: said out loud (a microphone), on its way, or not sent, to send again. */
@Composable
private fun UserMessage(item: ChatItem, onResend: (Long) -> Unit, onDiscard: (Long) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val waiting = item.pending && !item.failed
    Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(1f, 0f)) {
        Surface(
            color = if (item.failed) cs.errorContainer else cs.primaryContainer, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.padding(start = 40.dp),
        ) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = if (item.failed) 2.dp else 8.dp)) {
                SelectionContainer {
                    Text(markdownish(item.body), style = MaterialTheme.typography.bodyMedium, color = if (waiting) cs.onSurfaceVariant else Color.Unspecified)
                }
                val status = when {
                    item.failed -> "Not sent"
                    item.pending -> "Sending…"
                    else -> null
                }
                if (item.spoken || status != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        if (item.spoken) Icon(Icons.Default.Mic, contentDescription = "Said out loud", modifier = Modifier.size(14.dp))
                        status?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = if (item.spoken) 4.dp else 0.dp))
                        }
                    }
                }
                val key = item.key
                if (item.failed && key != null) {
                    val colors = ButtonDefaults.textButtonColors(contentColor = cs.onErrorContainer)
                    ChipFlow {
                        TextButton(onClick = { onResend(key) }, colors = colors) { Text("Send again") }
                        TextButton(onClick = { onDiscard(key) }, colors = colors) { Text("Remove") }
                    }
                }
            }
        }
    }
}

private fun senderIcon(kind: String): ImageVector = when (kind) {
    "overview" -> Icons.Default.Dashboard
    "app" -> Icons.Default.Notifications
    "factory" -> Icons.Default.PrecisionManufacturing
    "voice" -> Icons.Default.RecordVoiceOver
    "cli" -> Icons.Default.Terminal
    "person" -> Icons.Default.Person
    else -> Icons.Default.Forum
}

/**
 * A message the session got from someone other than the user (another session, the overview, Mindmill, a factory,
 * live voice, the command line, a person): on the left like a reply, in a colour of its own, with an icon for the
 * kind and who sent it above it. A long one starts folded.
 */
@Composable
private fun SenderMessage(item: ChatItem) {
    val from = item.from ?: return
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = Contrast.pick(
        listOf(
            cs.tertiaryContainer to cs.onTertiaryContainer,
            cs.secondaryContainer to cs.onSecondaryContainer,
            cs.surfaceContainerHighest to cs.onSurface,
        ),
        argb = { it.toArgb() },
    )
    val body = item.body.trim()
    val long = body.length > FOLD_CHARS || body.lines().size > FOLD_LINES
    var open by rememberSaveable(body) { mutableStateOf(!long) }
    val shown = if (open) body else body.lines().take(FOLD_LINES / 2).joinToString("\n").take(FOLD_CHARS / 2).trimEnd() + "…"
    Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(-1f, 0f)) {
        Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(end = 24.dp).animateContentSize()) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = if (long) 2.dp else 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(senderIcon(from.kind), contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(
                        from.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp),
                    )
                    if (item.spoken) {
                        Icon(Icons.Default.Mic, contentDescription = "Said out loud", modifier = Modifier.padding(start = 6.dp).size(14.dp))
                    }
                }
                if (body.isNotEmpty()) {
                    SelectionContainer {
                        Text(markdownish(shown), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (long) {
                    TextButton(onClick = { open = !open }, colors = ButtonDefaults.textButtonColors(contentColor = fg)) {
                        Text(if (open) "Show less" else "Show all")
                    }
                }
            }
        }
    }
}

private const val FOLD_CHARS = 700
private const val FOLD_LINES = 14

/**
 * A reply: Markdown, with its ```choices blocks as buttons when [onChoose] is given (the latest reply, while the
 * session waits for the user); otherwise the options are listed as plain text.
 */
@Composable
private fun AssistantMessage(text: String, onChoose: ((String) -> Unit)?) {
    val parts = remember(text) { ReplyParts.parse(text) }
    val trailing = remember(text) { ReplyParts.trailing(text) }
    Box(Modifier.fillMaxWidth(), contentAlignment = BiasAlignment(-1f, 0f)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(end = 24.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                parts.forEach { part ->
                    when (part) {
                        is ReplyPart.Text -> SelectionContainer { Text(markdownish(part.markdown), style = MaterialTheme.typography.bodyMedium) }
                        is ReplyPart.Choices -> if (onChoose != null && part == trailing) ChoiceButtons(part, onChoose) else ChoiceList(part)
                    }
                }
            }
        }
    }
}

/** Options to answer with, as buttons that wrap whole; the recommended one stands out. Several picks: tick, then send. */
@Composable
private fun ChoiceButtons(choices: ReplyPart.Choices, onChoose: (String) -> Unit) {
    val options = if (choices.strategies && choices.options.none { it.label.equals("No strategy", true) }) {
        choices.options + ChoiceOption("No strategy", false)
    } else choices.options
    var picked by remember(choices) { mutableStateOf(listOf<ChoiceOption>()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChipFlow {
            options.forEach { o ->
                val on = o in picked
                val label: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (choices.multi) {
                            Icon(if (on) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank, contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp).size(18.dp))
                        }
                        Column {
                            Text(o.label)
                            if (o.recommended) Text("Recommended", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                val click = {
                    if (choices.multi) picked = if (on) picked - o else picked + o
                    else onChoose(ReplyParts.answer(choices, listOf(o)))
                }
                if (o.recommended || on) Button(onClick = click) { label() } else OutlinedButton(onClick = click) { label() }
            }
        }
        if (choices.multi) {
            Button(enabled = picked.isNotEmpty(), onClick = { onChoose(ReplyParts.answer(choices, options.filter { it in picked })) }) {
                Text(if (picked.isEmpty()) "Pick one or more" else "Send ${picked.size} picked")
            }
        }
        Text("Or write your own answer below.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Options of an earlier reply, or of one that no longer waits: as they were offered, not to tap. */
@Composable
private fun ChoiceList(choices: ReplyPart.Choices) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        choices.options.forEach { o ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.RadioButtonUnchecked, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp))
                Text(o.label + if (o.recommended) " (recommended)" else "", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
fun ChatBubble(m: ChatItem) = ChatBubble(m.role, m.body, m.pending)

/** A plain message bubble: the user's on the right, anything else on the left; [label] under it (else "Sending…" while [pending]). */
@Composable
fun ChatBubble(role: String, text: String, pending: Boolean = false, label: String? = null) {
    val mine = role == "user"
    val quiet = role == "status" || role == "tool"
    val color = when {
        mine -> MaterialTheme.colorScheme.primaryContainer
        role == "error" -> MaterialTheme.colorScheme.errorContainer
        quiet -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) BiasAlignment(1f, 0f) else BiasAlignment(-1f, 0f)) {
        Surface(
            color = color, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 24.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                SelectionContainer {
                    Text(
                        if (quiet) AnnotatedString(text) else markdownish(text),
                        style = if (quiet) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                        color = if (pending) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    )
                }
                (label ?: "Sending…".takeIf { pending })?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Basic Markdown for chat: headings, **bold**, `code`, and bullets; the rest stays plain text. */
fun markdownish(text: String): AnnotatedString = buildAnnotatedString {
    val lines = text.lines()
    var inCode = false
    lines.forEachIndexed { i, raw ->
        if (raw.trimStart().startsWith("```")) {
            inCode = !inCode
            return@forEachIndexed
        }
        if (inCode) {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(raw) }
        } else {
            var line = raw
            val heading = Regex("^#{1,6}\\s+").find(line)
            if (heading != null) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(line.removeRange(heading.range)) }
            } else {
                Regex("^(\\s*)[-*]\\s+").find(line)?.let { m -> line = m.groupValues[1] + "• " + line.substring(m.range.last + 1) }
                inline(line)
            }
        }
        if (i < lines.lastIndex) append('\n')
    }
}

private fun AnnotatedString.Builder.inline(s: String) {
    val pattern = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
    var at = 0
    for (m in pattern.findAll(s)) {
        append(s.substring(at, m.range.first))
        val bold = m.groups[1]?.value
        if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groups[2]?.value.orEmpty()) }
        at = m.range.last + 1
    }
    append(s.substring(at))
}
