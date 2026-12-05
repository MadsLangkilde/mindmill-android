package dk.langkilde.mindmill.ui

import androidx.compose.foundation.layout.PaddingValues
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.net.toUri
import android.provider.Settings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import dk.langkilde.mindmill.delivery.BuildLabel
import dk.langkilde.mindmill.delivery.BuildProgress
import dk.langkilde.mindmill.delivery.Delivery
import dk.langkilde.mindmill.delivery.DeliveryFix
import dk.langkilde.mindmill.delivery.Diagnosis
import dk.langkilde.mindmill.delivery.InstallStep
import dk.langkilde.mindmill.delivery.PreviewWebViewClient
import dk.langkilde.mindmill.remote.BuildLog
import dk.langkilde.mindmill.remote.BuildSource
import dk.langkilde.mindmill.remote.ActionOutcome
import dk.langkilde.mindmill.remote.ActionRunner
import dk.langkilde.mindmill.remote.ConnectionState
import dk.langkilde.mindmill.remote.canRestartMindmill
import dk.langkilde.mindmill.remote.canStartMindmill
import dk.langkilde.mindmill.remote.isMissingAction
import dk.langkilde.mindmill.remote.repairTesting
import dk.langkilde.mindmill.remote.stopTest
import dk.langkilde.mindmill.remote.TestSources
import dk.langkilde.mindmill.remote.TestTarget
import dk.langkilde.mindmill.remote.bool
import dk.langkilde.mindmill.remote.int
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.obj
import dk.langkilde.mindmill.remote.objects
import dk.langkilde.mindmill.remote.string
import dk.langkilde.mindmill.remote.strings
import dk.langkilde.mindmill.remote.text
import dk.langkilde.mindmill.remote.userMessage
import dk.langkilde.mindmill.store.StoredPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

@Composable
fun TestScreen(nav: Nav) {
    val app = LocalApp.current
    val deliveries by app.deliveries.list.collectAsState()
    val steps by app.deliveries.steps.collectAsState()
    val cards by app.reviewCards.collectAsState()
    val starting by app.buildsStarting.collectAsState()
    val scopeId = rememberCurrentScope()
    var tick by remember { mutableIntStateOf(0) }
    val (state, retry) = rememberLoad(scopeId, trigger = tick) {
        app.call("test.status", jsonOf("scope" to app.currentScope)).also { r ->
            app.deliveries.merge(r.objects("deliveries").mapNotNull(Delivery::parse))
            app.reconcileBuilds(r)
            app.loadReviewCards()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        steps.filterValues { it == InstallStep.NeedsPermission }.keys.forEach(app.deliveries::permissionGranted)
    }
    val checking = state.value?.bool("checking") == true
    val mac = app.connection.pairedMacName ?: "the Mac"
    val targets = state.value?.objects("targets").orEmpty().filter { TestTarget.forAndroid(it.string("type")) }
    val buildable = TestTarget.list(state.value).filter { TestTarget.forAndroid(it.type) }
    val building = starting.isNotEmpty() || deliveries.any { it.isBuilding || it.fix?.underway == true } || buildable.any { it.working != null }
    LaunchedEffect(building, checking) {
        while (building || checking) {
            delay(if (checking) 3_000 else 5_000)
            tick++
        }
    }
    val picks by app.buildFrom.picks.collectAsState()
    val picked = picks[scopeId.orEmpty()]
    val (sources, retrySources) = rememberLoad(scopeId) { app.testSources(scopeId).also { app.buildFrom.reconcile(scopeId, it) } }
    var detecting by remember { mutableStateOf(false) }
    var rechecking by remember { mutableStateOf(false) }
    var repair by remember { mutableStateOf<RepairNote?>(null) }
    var stopping by remember { mutableStateOf(emptySet<String>()) }
    val problems by app.buildProblems.collectAsState()
    val ui = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        app.testScreenVisible = true
        onPauseOrDispose { app.testScreenVisible = false }
    }
    val here = deliveries.filter { it.scope == null || it.scope == scopeId }
    val latest = buildable.associate { it.id to BuildProgress.latest(it.id, here) }
    val problem = buildable.associate { t -> t.id to problems[t.id]?.takeIf { it.appliesTo(latest[t.id]) } }
    val onCard = buildable.associate { t -> t.id to BuildProgress.onCard(latest[t.id], problem[t.id], t.working) }
    val shown = onCard.values.mapNotNull { it?.id }.toSet()
    val review = cards.filter { app.isForReview(it) && it.string("delivery") !in shown }
    val earlier = here.filter { it.id !in shown }
    fun fromLabel(d: Delivery) = d.session?.let { id -> sources.value?.find(id)?.let { "From ${it.label}" } ?: "From a session's version" }

    fun checkAgain() {
        rechecking = true
        ui.launch {
            runCatching { app.call("action.run", jsonOf("name" to "test.check", "params" to jsonOf("scope" to scopeId)), 5 * 60_000L) }
                .onFailure { app.done(it.userMessage(), error = true) }
            rechecking = false
            retry()
        }
    }

    fun fixTesting(from: String) {
        if (repair?.running == true) return
        repair = RepairNote(from, running = true)
        ui.launch {
            val runner = ActionRunner({ m, p -> app.call(m, p, REPAIR_TIMEOUT_MS) }, app.confirmations::ask)
            repair = try {
                val o = runner.repairTesting(scopeId)
                when {
                    o.isMissingAction("test.repair") ->
                        RepairNote(from, "Update Mindmill on $mac to fix testing from the phone. Restarting Mindmill there does much the same.", error = true)
                    o.status == ActionOutcome.Status.DONE -> RepairNote(from, o.speech.ifBlank { "Testing on $mac is fixed. Build again." })
                    o.status == ActionOutcome.Status.CANCELLED -> null
                    else -> RepairNote(from, o.speech.ifBlank { "Fixing testing didn't work." }, error = true)
                }
            } catch (e: Exception) {
                RepairNote(from, e.userMessage(), error = true)
            }
            retry()
        }
    }

    fun stop(t: TestTarget) {
        stopping = stopping + t.id
        ui.launch {
            try {
                val o = app.actions.stopTest(t.id, scopeId)
                when {
                    o.isMissingAction("test.stop") -> app.done("Update Mindmill on $mac to stop a build from the phone.", error = true)
                    o.status == ActionOutcome.Status.DONE -> app.done(o.speech.ifBlank { "Stopped building ${t.title}." })
                    o.status == ActionOutcome.Status.FAILED -> app.done(o.speech.ifBlank { "Couldn't stop building ${t.title}." }, error = true)
                    else -> Unit
                }
            } catch (e: Exception) {
                app.done(e.userMessage(), error = true)
            }
            stopping = stopping - t.id
            retry()
        }
    }

    RefreshList(state.refreshing, retry) {
        item { LoadStatus(state, retry) }
        if (state.value != null) item {
            SectionTitle("Build and install on this phone")
            if (checking) {
                Text("Checking what $mac can build…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            when {
                buildable.isNotEmpty() -> {
                    BuildFromPicker(sources, picked, retrySources) { app.buildFrom.pick(scopeId, it) }
                    buildable.forEach { t ->
                        val d = onCard[t.id]
                        TargetBuildCard(
                            t, d, d?.let { steps[it.id] }, asking = t.id in starting, problem = problem[t.id]?.message,
                            review = d?.let { cards.firstOrNull { c -> c.string("delivery") == it.id && app.isForReview(c) } },
                            from = d?.let(::fromLabel), checking = checking, nav = nav, onChanged = { tick++ },
                            stopping = t.id in stopping, repair = repair?.takeIf { it.from == t.id },
                            onBuild = { app.requestTestBuild(t, scopeId, TestSources.sessionToBuild(picked, sources.value)) },
                            onStop = { stop(t) }, onRepair = { fixTesting(t.id) },
                        )
                    }
                    if (!checking && buildable.any { it.whyNot != null }) {
                        OutlinedButton(enabled = !rechecking, onClick = ::checkAgain) { Text(if (rechecking) "Checking $mac again…" else "Check $mac again") }
                    }
                }
                else -> {
                    Text(
                        state.value.string("note") ?: "Mindmill hasn't found anything to build in this project yet.",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp),
                    )
                    OutlinedButton(enabled = !detecting, onClick = {
                        detecting = true
                        ui.launch {
                            app.runAndReport("test.detect", jsonOf("scope" to scopeId))
                            detecting = false
                            retry()
                        }
                    }) { Text(if (detecting) "Looking…" else "Look for what can be tested") }
                }
            }
        }
        if (review.isNotEmpty()) {
            item { SectionTitle("Waiting for your review") }
            items(review, key = { it.text("id").orEmpty() }) { c -> ReviewCard(c) }
        }
        val findings = state.value?.obj("compatibility")?.objects("findings").orEmpty()
        if (earlier.isNotEmpty() || targets.isNotEmpty() || findings.isNotEmpty()) item {
            Spacer(Modifier.size(12.dp))
            if (earlier.isNotEmpty()) MoreOptions("Earlier builds (${earlier.size})") {
                earlier.forEach { d -> EarlierBuildRow(d, steps[d.id], nav, fromLabel(d)) }
            }
            if (targets.isNotEmpty() || findings.isNotEmpty()) MoreOptions("Set-up on $mac") {
                Text("Change it on $mac.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                targets.forEach { t -> TargetCard(t) }
                findings.forEach { f ->
                    ListRow(f.string("title").orEmpty(),
                        subtitle = listOfNotNull(f.string("detail"), f.string("canStill")?.let { "Can still: $it" }, f.string("cannot")?.let { "Can't: $it" })
                            .joinToString("\n"))
                }
            }
        }
        item {
            if (earlier.isEmpty() && targets.isEmpty() && findings.isEmpty()) Spacer(Modifier.size(12.dp))
            Troubleshooting(
                mac, repair = repair?.takeIf { it.from == TROUBLESHOOTING }, rechecking = rechecking,
                onRepair = { fixTesting(TROUBLESHOOTING) }, onCheck = ::checkAgain,
            )
        }
    }
}

/** Fixing testing (`test.repair`), from a build's card or from Troubleshooting ([from]), and what the Mac said. */
private data class RepairNote(val from: String, val text: String? = null, val error: Boolean = false, val running: Boolean = false)

private const val TROUBLESHOOTING = "troubleshooting"

/** Fixing testing stops what hangs and looks at the Mac's tools again, which can take a while. */
private const val REPAIR_TIMEOUT_MS = 3 * 60_000L

/**
 * For when testing misbehaves in a way the Mac can't tell: fix testing, restart Mindmill, look at the Mac's tools
 * again. Always on Test, folded away, and usable while the Mac doesn't answer.
 */
@Composable
private fun Troubleshooting(mac: String, repair: RepairNote?, rechecking: Boolean, onRepair: () -> Unit, onCheck: () -> Unit) {
    val app = LocalApp.current
    val conn by app.connection.state.collectAsState()
    val connected = conn is ConnectionState.Connected
    MoreOptions("Troubleshooting") {
        TroubleRow("Builds hang, fail at once, or can't find their tools.") {
            OutlinedButton(enabled = connected && repair?.running != true, onClick = onRepair) {
                Text(if (repair?.running == true) "Fixing testing…" else "Fix testing")
            }
        }
        Text(
            "Stops builds that hang, Gradle's background processes and dev servers on $mac, then reads its shell settings and tools again.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RepairResult(repair)
        TroubleRow("Nothing else helps, or $mac stops answering.") { RestartMindmillButton(outlined = true) }
        Text(
            "Quits Mindmill on $mac and opens it again; the phone reconnects by itself. Builds under way stop.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TroubleRow("A tool was installed or set up since.") {
            OutlinedButton(enabled = connected && !rechecking, onClick = onCheck) { Text(if (rechecking) "Checking $mac again…" else "Check $mac again") }
        }
        Text(
            "Looks at $mac's tools and this project's set-up again.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

@Composable
private fun TroubleRow(whenText: String, button: @Composable () -> Unit) {
    Text(whenText, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
    button()
}

@Composable
private fun RepairResult(repair: RepairNote?) {
    val r = repair ?: return
    if (r.running) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        return
    }
    r.text?.let { NoticeBar(it, Modifier.padding(vertical = 6.dp), error = r.error) }
}

/**
 * Which version Build builds: this Mac's own copy, or the one a Build session works on in its own copy (`test.sources`).
 * Labels are shortened to keep the menu narrow; the whole title and branch show under the pick and in the menu. A Mac
 * without sessions' versions shows nothing here.
 */
@Composable
private fun BuildFromPicker(state: Loaded<TestSources>, picked: BuildSource?, onRetry: () -> Unit, onPick: (BuildSource?) -> Unit) {
    val sources = state.value
    if (sources?.supported == false) return
    var open by remember { mutableStateOf(false) }
    val current = if (sources == null) picked else picked?.let { sources.find(it.id) }
    val label = current?.label ?: sources?.localLabel ?: TestSources.LOCAL
    val full = when {
        current != null -> current.fullLabel.takeIf { current.isShortened }
        else -> sources?.localFullLabel?.takeIf { sources.isLocalShortened }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Box(Modifier.fillMaxWidth()) {
            OutlinedCard(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Build from", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                        val detail = if (state.loading) "Looking for sessions' versions…" else full
                        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    if (state.loading) CircularProgressIndicator(Modifier.padding(start = 8.dp).size(18.dp), strokeWidth = 2.dp)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(max = 320.dp)) {
                SourceItem(sources?.localLabel ?: TestSources.LOCAL, sources?.localFullLabel?.takeIf { sources.isLocalShortened }, current == null) {
                    open = false
                    onPick(null)
                }
                sources?.sessions?.forEach { s ->
                    SourceItem(s.label, s.fullLabel.takeIf { s.isShortened }, current?.id == s.id) {
                        open = false
                        onPick(s)
                    }
                }
                when {
                    sources == null -> DropdownMenuItem(
                        text = { Text("Looking for sessions' versions…") }, onClick = {}, enabled = false,
                        leadingIcon = { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) },
                    )
                    sources.sessions.isEmpty() -> DropdownMenuItem(
                        text = { Text("No session has its own version of this project.") }, onClick = {}, enabled = false,
                        leadingIcon = { Spacer(Modifier.size(24.dp)) },
                    )
                }
            }
        }
        Text(
            "Build the project's own copy, or the version a Build session works on in a copy of its own.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        state.error?.let {
            NoticeBar("Couldn't list the sessions' versions. $it", Modifier.padding(top = 4.dp), actionLabel = "Try again", onAction = onRetry, error = true)
        }
    }
}

@Composable
private fun SourceItem(label: String, full: String?, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                full?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        leadingIcon = { if (selected) Icon(Icons.Default.Check, contentDescription = "Picked") else Spacer(Modifier.size(24.dp)) },
        onClick = onClick,
    )
}

/**
 * One target, with its latest build from start to finish: built on the Mac, sent here, installed, each step ticked off
 * or saying what went wrong, and the one thing to do next. While it builds: what the Mac is doing and for how long,
 * Stop and its output so far. A failed build says why and offers what fixes it. A build a session or factory made is
 * reviewed here too.
 */
@Composable
private fun TargetBuildCard(
    t: TestTarget, latest: Delivery?, step: InstallStep?, asking: Boolean, problem: String?, review: JsonObject?, from: String?,
    checking: Boolean, nav: Nav, onChanged: () -> Unit, stopping: Boolean, repair: RepairNote?, onBuild: () -> Unit, onStop: () -> Unit, onRepair: () -> Unit,
) {
    val app = LocalApp.current
    val context = LocalContext.current
    val mac = app.connection.pairedMacName ?: "the Mac"
    val ticking = asking || t.working != null || latest?.isBuilding == true || step is InstallStep.Installing
    val now = rememberNow(ticking)
    val p = BuildProgress.of(t.kind, mac, latest, step, asking, problem, t.working, now)
    val blocked = t.whyNot
    var fixing by rememberSaveable(latest?.id) { mutableStateOf(false) }
    val uninstalled = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) latest?.let(app.deliveries::install)
    }
    fun uninstall(pkg: String) {
        @Suppress("DEPRECATION")
        val ask = Intent(Intent.ACTION_UNINSTALL_PACKAGE, "package:$pkg".toUri()).putExtra(Intent.EXTRA_RETURN_RESULT, true)
        runCatching { uninstalled.launch(ask) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$pkg".toUri())) }
        }
    }
    SectionCard {
        Text(t.title, style = MaterialTheme.typography.titleMedium)
        Text(
            listOfNotNull(p.headline.words, latest?.takeIf { !asking || it.isBuilding }?.label).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        from?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
        if (p.steps.isNotEmpty()) Column(Modifier.padding(top = 8.dp)) { p.steps.forEach { StepRow(it) } }
        p.note?.let { NoticeBar(it, Modifier.padding(top = 6.dp), error = true) }
        p.diagnosis?.let { d ->
            d.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
            latest?.message?.takeIf { m -> m.isNotBlank() && m != d.title && d.detail?.contains(m) != true }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (blocked != null && !checking && p.next == BuildProgress.Next.BUILD) {
            Text(
                if (t.unavailable != null) blocked else "$blocked. Finish its set-up on $mac.",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (p.next == BuildProgress.Next.ALLOW_INSTALLS && latest != null) InstallPermissionGuide(latest)
        val pkg = (step as? InstallStep.Failed)?.uninstall
        if (p.next == BuildProgress.Next.UNINSTALL) {
            Text("Android asks you before it uninstalls anything; then this build installs.", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp))
        }
        ChipFlow(Modifier.padding(top = 8.dp)) {
            when {
                p.isBuilding -> {
                    if (t.working != null || latest?.isBuilding == true) {
                        OutlinedButton(enabled = !stopping, onClick = onStop) { Text(if (stopping) "Stopping…" else "Stop") }
                    }
                    latest?.takeIf { it.isBuilding }?.let { d ->
                        TextButton(onClick = { nav.go(Screen.BuildLog(d.id, d.title)) }) { Text("Show output") }
                    }
                }
                p.fixes.isNotEmpty() -> p.fixes.filter { it != Diagnosis.Fix.RETRY || blocked == null }.forEachIndexed { i, fix ->
                    FixButton(fix, primary = i == 0, repairing = repair?.running == true, onBuild = onBuild, onRepair = onRepair)
                }
                else -> when (p.next) {
                    BuildProgress.Next.BUILD -> if (blocked == null) Button(onClick = onBuild) { Text(if (latest == null) t.buildLabel else "Build again") }
                    BuildProgress.Next.INSTALL -> latest?.let { d ->
                        Button(onClick = { app.deliveries.install(d) }) { Text(if (p.headline == BuildProgress.Headline.NOT_INSTALLED) "Try again" else "Install") }
                    }
                    BuildProgress.Next.UNINSTALL -> {
                        if (pkg != null) Button(onClick = { uninstall(pkg) }) { Text("Uninstall the old copy") }
                        latest?.let { d -> TextButton(onClick = { app.deliveries.install(d) }) { Text("Try again") } }
                    }
                    BuildProgress.Next.OPEN -> latest?.let { d -> OpenButtons(d, nav) }
                    BuildProgress.Next.OPEN_SESSION -> latest?.fix?.let { f ->
                        Button(onClick = { nav.go(Screen.SessionChat(f.session, f.title ?: "Session")) }) { Text("Open the session") }
                    }
                    BuildProgress.Next.WAIT, BuildProgress.Next.ALLOW_INSTALLS -> Unit
                }
            }
            if (p.offerFix && latest != null && !fixing) OutlinedButton(onClick = { fixing = true }) { Text("Have $mac fix it") }
            val buildAgain = p.next in setOf(BuildProgress.Next.INSTALL, BuildProgress.Next.UNINSTALL, BuildProgress.Next.OPEN, BuildProgress.Next.ALLOW_INSTALLS,
                BuildProgress.Next.OPEN_SESSION)
            if (buildAgain && blocked == null) TextButton(onClick = onBuild) { Text("Build again") }
            if (latest?.hasLog == true && !latest.isBuilding) TextButton(onClick = { nav.go(Screen.BuildLog(latest.id, latest.title)) }) { Text("Show log") }
            latest?.fix?.takeIf { p.next != BuildProgress.Next.OPEN_SESSION && (it.pending || it.underway) }?.let { f ->
                TextButton(onClick = { nav.go(Screen.SessionChat(f.session, f.title ?: "Session")) }) { Text("Open the session") }
            }
        }
        if (fixing && latest != null) FixComposer(latest, mac, onDone = { fixing = false; onChanged() })
        RepairResult(repair)
        review?.let { ReviewBody(it, build = latest) }
    }
}

/**
 * Asking the Mac to fix a build: anything to add, and whether the build's own session goes on (the default) or a new
 * one starts. The Mac builds it again when the session is done; an APK installs here by itself.
 */
@Composable
private fun FixComposer(d: Delivery, mac: String, onDone: () -> Unit) {
    val app = LocalApp.current
    val ui = rememberCoroutineScope()
    var note by rememberSaveable(d.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun ask(newSession: Boolean) {
        busy = true
        ui.launch {
            val asked = app.fixTestBuild(d, note, newSession)
            busy = false
            if (asked != null) {
                note = ""
                onDone()
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            (if (d.session != null) "Its session on $mac is asked to fix it, with the build's log." else "A new session on $mac is asked to fix it, with the build's log.") +
                " When it's done, $mac builds it again" + (if (d.kind == "apk") " and it installs here." else " and sends it here."),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(note, { note = it }, label = { Text("Anything to add (optional)") }, minLines = 2, enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        ChipFlow(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = { ask(false) }) { Text(if (busy) "Asking $mac…" else "Fix it") }
            if (d.session != null) OutlinedButton(enabled = !busy, onClick = { ask(true) }) { Text("In a new session") }
            TextButton(enabled = !busy, onClick = onDone) { Text("Cancel") }
        }
    }
}

/** One fix a failed build offers: build again, fix testing on the Mac, or restart Mindmill there. */
@Composable
private fun FixButton(fix: Diagnosis.Fix, primary: Boolean, repairing: Boolean, onBuild: () -> Unit, onRepair: () -> Unit) {
    when (fix) {
        Diagnosis.Fix.RESTART -> RestartMindmillButton(outlined = !primary, short = true)
        else -> {
            val label = if (fix == Diagnosis.Fix.REPAIR && repairing) "Fixing testing…" else fix.label
            val enabled = !(fix == Diagnosis.Fix.REPAIR && repairing)
            val onClick = if (fix == Diagnosis.Fix.REPAIR) onRepair else onBuild
            if (primary) Button(enabled = enabled, onClick = onClick) { Text(label) }
            else OutlinedButton(enabled = enabled, onClick = onClick) { Text(label) }
        }
    }
}

/** The time now, once a second while [ticking]: how long a build has run, and when an install has hung. */
@Composable
private fun rememberNow(ticking: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ticking) {
        now = System.currentTimeMillis()
        while (ticking) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
private fun StepRow(s: BuildProgress.Step) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (s.state) {
                BuildProgress.State.DONE -> Icon(Icons.Default.CheckCircle, contentDescription = "Done", tint = cs.primary)
                BuildProgress.State.ACTIVE -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                BuildProgress.State.FAILED -> Icon(Icons.Default.ErrorOutline, contentDescription = "Didn't work", tint = cs.error)
                BuildProgress.State.TODO -> Icon(Icons.Default.RadioButtonUnchecked, contentDescription = "Not yet", tint = cs.outline)
            }
        }
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 2.dp)) {
            Text(s.title, style = MaterialTheme.typography.bodyLarge, color = if (s.state == BuildProgress.State.TODO) cs.onSurfaceVariant else cs.onSurface)
            s.detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = if (s.state == BuildProgress.State.FAILED) cs.error else cs.onSurfaceVariant)
            }
            if (s.bar) {
                val done = s.progress
                if (done != null) LinearProgressIndicator(progress = { done }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun OpenButtons(d: Delivery, nav: Nav) {
    val context = LocalContext.current
    when (d.kind) {
        "preview" -> Button(onClick = { nav.go(Screen.Web(d.title, PreviewWebViewClient.url(d.id), preview = true)) }) { Text("Open preview") }
        else -> d.url?.let { url ->
            Button(onClick = { nav.go(Screen.Web(d.title, url, preview = false)) }) { Text("Open") }
            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } }) { Text("Open in browser") }
        }
    }
}

/** An older build: one line of what became of it, with its log and, for an APK, installing it after all. */
@Composable
private fun EarlierBuildRow(d: Delivery, step: InstallStep?, nav: Nav, from: String?) {
    val app = LocalApp.current
    val (words, status) = when {
        step == InstallStep.Installed || (step == null && d.state == "installed") -> "Installed" to Status.DONE
        step is InstallStep.Failed || (step == null && d.state == "sent" && d.message != null) -> "Not installed" to Status.FAILED
        step is InstallStep.Downloading || step is InstallStep.Installing -> "Installing" to Status.RUNNING
        d.isBuilding -> "Building" to Status.RUNNING
        d.hasFailed -> "Build failed" to Status.FAILED
        d.kind == "apk" -> "Built" to Status.IDLE
        else -> "Ready to open" to Status.IDLE
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(d.title, style = MaterialTheme.typography.bodyLarge)
        ChipFlow(Modifier.padding(top = 2.dp)) {
            StatusChip(words, status)
            d.label?.let { InfoChip(it) }
            from?.let { InfoChip(it) }
            d.fix?.let { f ->
                InfoChip(when {
                    f.state == DeliveryFix.State.FIXED -> "Fixed in a later build"
                    f.state == DeliveryFix.State.FAILED -> "The fix didn't build"
                    else -> "Being fixed"
                })
            }
        }
        (step as? InstallStep.Failed)?.let { Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (d.hasFailed) (d.diagnosis?.title ?: d.message)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (step == InstallStep.NeedsPermission) InstallPermissionGuide(d)
        ChipFlow {
            when {
                d.canInstall && step !is InstallStep.Downloading && step !is InstallStep.Installing ->
                    TextButton(onClick = { app.deliveries.install(d) }) { Text(if (words == "Installed") "Install again" else "Install") }
                !d.isBuilding && !d.hasFailed && d.kind != "apk" -> OpenButtons(d, nav)
            }
            if (d.hasLog && !d.isBuilding) TextButton(onClick = { nav.go(Screen.BuildLog(d.id, d.title)) }) { Text("Show log") }
        }
        androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun InstallPermissionGuide(d: Delivery) {
    val app = LocalApp.current
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Let Mindmill install test builds", style = MaterialTheme.typography.titleSmall)
            Text(
                "1. Tap Open settings.\n2. Turn on “Allow from this source” for Mindmill.\n3. Come back here and tap Check again.",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp),
            )
            ChipFlow {
                Button(onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()),
                        )
                    }
                }) { Text("Open settings") }
                OutlinedButton(onClick = {
                    if (app.deliveries.canInstall()) app.deliveries.install(d) else app.done("Not allowed yet. Turn on “Allow from this source” for Mindmill.", error = true)
                }) { Text("Check again") }
            }
        }
    }
}

@Composable
private fun TargetCard(t: JsonObject) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(t.string("title") ?: t.text("id").orEmpty(), style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull(t.string("methodTitle") ?: t.string("method"), if (t.bool("ready") == true) "Ready" else "Not ready").joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            t.objects("checklist").forEach { c ->
                val mark = when (c.string("status")) { "ok" -> "✓"; "missing" -> "✗"; else -> "?" }
                Text("$mark ${c.string("title").orEmpty()}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                if (c.string("status") != "ok") c.string("help")?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
fun ReviewCard(card: JsonObject) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) { ReviewBody(card, build = null) }
    }
}

/**
 * A review card's verdict: what to do, what changed, its tests and pictures, and Approve, Ask for a change or Pause.
 * [build]: it sits in that build's card, which already names the target and installs the build.
 */
@Composable
private fun ReviewBody(card: JsonObject, build: Delivery?) {
    val inBuild = build != null
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val id = card.text("id").orEmpty()
    var changing by rememberSaveable(id) { mutableStateOf(false) }
    var change by rememberSaveable(id) { mutableStateOf("") }
    var showLines by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun respond(action: String, text: String? = null) {
        busy = true
        scope.launch {
            try {
                val r = app.call("review.respond", jsonOf("card" to id, "action" to action, "text" to text))
                app.done(r.string("speech") ?: "Sent.")
                if (action == "approve" || action == "change") app.dropReviewCard(id)
            } catch (e: Exception) {
                app.done(e.userMessage(), error = true)
            } finally {
                busy = false
            }
        }
    }

    val actions = card.strings("actions").ifEmpty { listOf("approve", "pause", "change") }
    if (build != null) {
        androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 10.dp, bottom = 6.dp))
        Text(BuildLabel.reviewTitle(build.number), style = MaterialTheme.typography.titleSmall)
    } else {
        Text(card.string("title").orEmpty(), style = MaterialTheme.typography.titleMedium)
    }
    Text(
        BuildLabel.reviewHint(build?.kind, actions, factory = card.string("factory") != null),
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp),
    )
    val origin = listOfNotNull(card.text("workItem")?.let { "#$it" }, card.string("factory")?.let { "from the factory" }, card.string("session")?.let { "from its session" })
    if (origin.isNotEmpty()) Text(origin.joinToString(" · ").replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
    card.string("summary")?.takeIf { it.isNotBlank() }?.let { summary ->
        if (inBuild) MoreOptions("What changed") { Text(summary, style = MaterialTheme.typography.bodySmall) }
        else Text(summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
    }
    card.obj("tests")?.let { t ->
        val passed = t.int("passed") ?: 0
        val failed = t.int("failed") ?: 0
        if (passed + failed > 0) {
            FoldToggle("Tests: $passed passed" + if (failed > 0) ", $failed failed" else "", showLines, { showLines = !showLines })
            if (showLines) t.strings("lines").forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    card.objects("images").forEach { img -> ReviewImage(id, img) }
    ChipFlow(Modifier.padding(top = 8.dp)) {
        if ("approve" in actions) Button(enabled = !busy, onClick = { respond("approve") }) { Text("Approve") }
        if ("change" in actions) OutlinedButton(enabled = !busy, onClick = { changing = !changing }) { Text("Ask for a change") }
        if ("pause" in actions) TextButton(enabled = !busy, onClick = { respond("pause") }) { Text("Pause") }
    }
    if (!inBuild && "install" in actions) {
        Text("Its build is under Earlier builds, to install.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
    if (changing) {
        OutlinedTextField(change, { change = it }, label = { Text("What should change?") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        Button(enabled = change.isNotBlank() && !busy, onClick = { respond("change", change.trim()); change = ""; changing = false }) {
            Text("Send")
        }
    }
}

@Composable
private fun ReviewImage(cardId: String, img: JsonObject) {
    val title = img.string("title").orEmpty()
    val after = img.string("path")
    val before = img.string("before")
    if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
    if (before == null) {
        after?.let { PreviewImage(cardId, it, Modifier.fillMaxWidth()) }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 320.dp) {
            Column {
                Text("Before", style = MaterialTheme.typography.labelSmall)
                PreviewImage(cardId, before, Modifier.fillMaxWidth())
                Text("After", style = MaterialTheme.typography.labelSmall)
                after?.let { PreviewImage(cardId, it, Modifier.fillMaxWidth()) }
            }
        } else {
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f).padding(end = 4.dp)) {
                    Text("Before", style = MaterialTheme.typography.labelSmall)
                    PreviewImage(cardId, before, Modifier.fillMaxWidth())
                }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("After", style = MaterialTheme.typography.labelSmall)
                    after?.let { PreviewImage(cardId, it, Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

@Composable
private fun PreviewImage(delivery: String, path: String, modifier: Modifier) {
    val app = LocalApp.current
    val conn by app.connection.state.collectAsState()
    val image by produceState<ImageBitmap?>(null, delivery, path, conn is ConnectionState.Connected) {
        value = runCatching {
            val (_, bytes) = app.deliveries.previewFile(delivery, path)
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        }.getOrNull()
    }
    image?.let { Image(it, contentDescription = path, contentScale = ContentScale.FillWidth, modifier = modifier.padding(vertical = 4.dp)) }
        ?: Text("Loading image…", style = MaterialTheme.typography.bodySmall, modifier = modifier)
}

/**
 * What building and testing a delivery printed (`test.log`): the first error on top, then the log, monospaced and
 * selectable, starting at its end. While it still builds it follows the output, every 3 seconds, and stays at the end
 * when it was there. Long lines scroll sideways inside the log, never the screen.
 */
@Composable
fun BuildLogScreen(delivery: String, title: String) {
    val app = LocalApp.current
    val deliveries by app.deliveries.list.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val (state, retry) = rememberLoad(delivery, trigger = tick) { BuildLog.parse(app.call("test.log", jsonOf("delivery" to delivery), 60_000)) }
    val log = state.value
    val building = deliveries.any { it.id == delivery && it.isBuilding }
    val live = log?.live == true || (log == null && building)
    LaunchedEffect(live) {
        while (live) {
            delay(3_000)
            tick++
        }
    }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    val scroll = rememberScrollState(Int.MAX_VALUE)
    LaunchedEffect(scroll) {
        var lastMax = scroll.maxValue
        snapshotFlow { scroll.maxValue }.collect { max ->
            if (scroll.value >= lastMax - 24) scroll.scrollTo(max)
            lastMax = max
        }
    }
    Column(Modifier.fillMaxSize()) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
        when {
            state.waiting -> WaitingForMac(retry)
            state.loading && log == null -> {
                NoticeBar("Getting the build log from ${app.connection.pairedMacName ?: "the Mac"}…", Modifier.padding(vertical = 4.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            log?.live == true -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    "Still building: this follows what it prints.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        state.error?.let { NoticeBar(it, Modifier.padding(vertical = 4.dp), actionLabel = "Try again", onAction = retry, error = true) }
        log?.firstError?.let { first ->
            val cs = MaterialTheme.colorScheme
            Surface(color = cs.errorContainer, contentColor = cs.onErrorContainer, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text("First error", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(first, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)) }
                }
            }
        }
        when {
            log == null -> Unit
            log.log.isBlank() -> ListEmptyState(if (log.live) "Nothing printed yet." else "The build printed nothing.")
            else -> Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
                SelectionContainer {
                    Text(
                        log.log, style = mono, softWrap = false,
                        modifier = Modifier.verticalScroll(scroll).horizontalScroll(rememberScrollState()).padding(12.dp),
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(title: String, url: String, preview: Boolean) {
    val app = LocalApp.current
    Column(Modifier.fillMaxSize()) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = if (preview) PreviewWebViewClient(app.deliveries) else WebViewClient()
                    loadUrl(url)
                }
            },
            onRelease = { it.destroy() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@Composable
fun ConnectionScreen(nav: Nav) {
    val app = LocalApp.current
    val conn by app.connection.state.collectAsState()
    val settings by app.settings.collectAsState()
    val pairings by app.connection.pairings.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            MacsCard(nav)
            SectionCard("Your Mac") {
                val c = conn
                Text(
                    when (c) {
                        is ConnectionState.Connected -> "Connected to ${c.hello.name} at ${c.host}. ${c.hello.brain} is the brain." +
                            (c.hello.instance?.let { " Instance: ${it.name}." } ?: "")
                        is ConnectionState.Connecting -> "Connecting to ${c.macName}" + (c.host?.let { " at $it" } ?: "") + "…"
                        is ConnectionState.Reconnecting -> c.problem.message(c.macName) + " Trying again shortly."
                        is ConnectionState.Unreachable -> c.problem.message(c.macName)
                        is ConnectionState.MacClosed -> "Mindmill is closed on ${c.macName}."
                        else -> "Not paired."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (c is ConnectionState.Unreachable) {
                    c.problem.tips(c.macName).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                }
                if (c !is ConnectionState.Connected) {
                    val canStart = canStartMindmill(pairings.active, c)
                    ChipFlow(Modifier.padding(top = 8.dp)) {
                        if (canStart) {
                            StartMindmillButton(c, outlined = false)
                            OutlinedButton(onClick = { app.connection.connectNow() }) { Text(if (c is ConnectionState.MacClosed) "Connect" else "Retry now") }
                        } else {
                            Button(onClick = { app.connection.connectNow() }) { Text(if (c is ConnectionState.MacClosed) "Connect" else "Retry now") }
                        }
                        if (canRestartMindmill(pairings.active, c)) RestartMindmillButton(outlined = true)
                    }
                } else {
                    TextButton(onClick = { nav.go(Screen.RunAction("app.show", mapOf("screen" to "settings", "id" to "remote"))) }) {
                        Text("Show Remote settings on the Mac")
                    }
                }
            }
            SectionCard("Voice") {
                VoiceEngineLine(Modifier.padding(bottom = 4.dp))
                SwitchRow("Always use the phone's own voice", settings.keylessOnly, { v -> app.updateSettings { it.copy(keylessOnly = v) } },
                    detail = "Off: the Mac decides, and may use its real-time voice.")
                SwitchRow("Bluetooth headset or car", settings.routeToHeadset, { v -> app.updateSettings { it.copy(routeToHeadset = v) } },
                    detail = "Talk through it when one is connected.")
                VoiceApiSection(Modifier.padding(top = 6.dp))
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                SectionCard("Look") {
                    SwitchRow("Wallpaper colours", settings.wallpaperColours, { v -> app.updateSettings { it.copy(wallpaperColours = v) } },
                        detail = "Off: Mindmill's own navy and cream. On: colours from your wallpaper.")
                }
            }
        }
    }
}

/**
 * Every Mac the phone is paired with: which one it talks to and how that connection is, switching to another,
 * pairing one more, and removing one (asked first).
 */
@Composable
private fun MacsCard(nav: Nav) {
    val app = LocalApp.current
    val conn by app.connection.state.collectAsState()
    val pairings by app.connection.pairings.collectAsState()
    var removing by remember { mutableStateOf<StoredPairing?>(null) }
    SectionCard(if (pairings.macs.size > 1) "Your Macs" else "Your Mac") {
        pairings.macs.forEachIndexed { i, mac ->
            val active = pairings.isActive(mac)
            val (status, tone) = macStatus(mac, active, conn)
            ListRow(
                mac.macName,
                subtitle = status,
                leading = { IconBadge(Icons.Default.LaptopMac, size = 36.dp) },
                divider = i < pairings.macs.lastIndex,
                below = {
                    Column {
                        if (active) StatusChip("In use", tone)
                        ChipFlow(Modifier.padding(top = 4.dp)) {
                            if (!active) OutlinedButton(onClick = { app.switchMac(mac.fingerprint) }) { Text("Switch to this Mac") }
                            TextButton(onClick = { removing = mac }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                        }
                        if (active) {
                            MoreOptions("Details") {
                                Text("Addresses: ${mac.orderedHosts.joinToString(", ")}, port ${mac.port}", style = MaterialTheme.typography.bodySmall)
                                Text("Certificate: ${mac.fingerprint.chunked(4).joinToString(" ")}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                },
            )
        }
        Button(onClick = { nav.go(Screen.PairMac()) }, modifier = Modifier.padding(top = 8.dp)) { Text("Pair another Mac") }
    }
    removing?.let { mac ->
        val next = pairings.removed(mac.fingerprint).active?.takeIf { pairings.isActive(mac) }
        ConfirmDialog(
            "Remove ${mac.macName}?",
            "The phone forgets ${mac.macName} and its pairing. To use it again you need a new pairing code from that Mac." +
                (next?.let { " The phone switches to ${it.macName}." } ?: ""),
            "Remove",
            onConfirm = { app.removeMac(mac.fingerprint) },
            onDismiss = { removing = null },
        )
    }
}
