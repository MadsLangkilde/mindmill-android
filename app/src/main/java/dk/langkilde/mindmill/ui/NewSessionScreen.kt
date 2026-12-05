package dk.langkilde.mindmill.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.text
import kotlinx.coroutines.launch

private val planExamples = listOf(
    "What needs me today?",
    "Start my next meeting on the Mac and transcribe it",
    "Make a factory for the bugs in this project",
    "What did we decide about login?",
)

private val buildExamples = listOf(
    "Find and fix the failing tests",
    "What changed in this project this week?",
    "Review my open pull request",
)

private val buildQuestions = listOf(
    "What changed in this project this week?",
    "How does signing in work in this code?",
    "Why might the tests be failing?",
)

/**
 * Ask Mindmill: what it can do and some things to try. Nothing is made until the user writes or says something;
 * then `session.new` starts a session with it as the first message, in the mode's space and the phone's project, and
 * the session opens in place of this screen. In Plan it is an assistant session, which can do anything Mindmill can.
 * Talking live starts the session from the first thing said and keeps talking in it: through the Mac's voice API
 * (Gemini, OpenAI…) when it has one, else with the phone's own speech.
 *
 * [ask]: a question (`ask`), kept like any session but listed apart from the work, and offered incognito, of which
 * nothing is kept. Without it (New session in a sessions list) it is a work session.
 */
@Composable
fun NewSessionScreen(nav: Nav, mode: Mode, ask: Boolean = true) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var incognito by rememberSaveable { mutableStateOf(false) }
    val secret = ask && incognito
    val live by app.liveChat.ui.collectAsState()
    val startLive = rememberLiveStarter()
    var starting by remember { mutableStateOf(false) }
    var giveBack by remember { mutableStateOf<String?>(null) }
    val locked = sendLock() != null
    val brain = app.connection.hello?.brain ?: "Claude"
    val voiceUi by app.voice.ui.collectAsState()
    val apiHere = (voiceUi.active || voiceUi.starting) && voiceUi.newSession != null && voiceUi.session == null
    val liveHere = live.active && live.fromNew || apiHere

    LaunchedEffect(live.session, live.fromNew) {
        val id = live.session
        if (live.active && live.fromNew && id != null) {
            app.liveChat.handedOver()
            nav.replace(Screen.SessionChat(id, "New session"))
        }
    }
    LaunchedEffect(voiceUi.session, voiceUi.newSession) {
        val id = voiceUi.session
        if (voiceUi.active && voiceUi.newSession != null && id != null) nav.replace(Screen.SessionChat(id, "New session"))
    }

    fun start(text: String) {
        if (starting) return
        starting = true
        scope.launch {
            try {
                val r = app.call("session.new", jsonOf(
                    "space" to mode.id, "scope" to app.currentScope, "message" to text,
                    "assistant" to (if (mode == Mode.PLAN) true else null),
                    "ask" to (if (ask) true else null),
                    "incognito" to (if (secret) true else null),
                ))
                val id = r.text("id") ?: throw IllegalStateException("The Mac didn't start a session.")
                nav.replace(Screen.SessionChat(id, text.lineSequence().first().take(60)))
            } catch (e: Exception) {
                giveBack = text
                app.notSent(e)
            } finally {
                starting = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                when {
                    mode == Mode.PLAN -> "Ask for anything Mindmill can do: start a meeting, find a decision, change a factory, answer a question. " +
                        "It asks before anything risky; answer it in the session."
                    ask -> "Ask about the project and its code. $brain looks in the code and answers; it is kept under Questions, " +
                        "apart from the work sessions."
                    else -> "Describe the work: a bug to fix, a feature to build, a question about the code. $brain works in the " +
                        "project's code and asks before anything leaves the Mac."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (ask) {
                SwitchRow(
                    "Incognito", incognito, { incognito = it },
                    detail = "Nothing of it is kept: it's gone when you archive it or when Mindmill quits on the Mac.",
                    enabled = !starting && !liveHere,
                )
            }
            SectionTitle("Try")
            ChipFlow {
                when {
                    mode == Mode.PLAN -> planExamples
                    ask -> buildQuestions
                    else -> buildExamples
                }.forEach { e ->
                    SuggestionChip(onClick = { start(e) }, enabled = !starting && !locked, label = { Text(e) })
                }
            }
            if (starting) Loading(Modifier.padding(top = 12.dp), text = "Starting the session…")
        }
        if (apiHere) {
            ApiLiveTurn(app.voice, voiceUi)
        } else if (liveHere) {
            LiveTurn(app.liveChat, live)
        }
        Composer(
            placeholder = when {
                mode == Mode.PLAN -> "Ask Mindmill…"
                ask -> "Ask about the project…"
                else -> "What should it build or fix?"
            },
            draftKey = "new-${mode.id}" + if (ask) "" else "-work",
            slash = SlashSource(null, app.currentScope),
            onSend = ::start,
            liveHere = liveHere,
            onLive = { startLive { app.startLiveNew(mode.id, app.currentScope, assistant = mode == Mode.PLAN, ask = ask, incognito = secret) } },
            onEndLive = { app.endLive() },
            giveBack = giveBack,
            onGivenBack = { giveBack = null },
        )
    }
}
