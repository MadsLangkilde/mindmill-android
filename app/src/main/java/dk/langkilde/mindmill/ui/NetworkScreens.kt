package dk.langkilde.mindmill.ui

import androidx.compose.ui.Alignment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.langkilde.mindmill.remote.NearbyMindmill
import dk.langkilde.mindmill.remote.MindmillProbe
import dk.langkilde.mindmill.remote.ConnectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import dk.langkilde.mindmill.remote.AccessRule
import dk.langkilde.mindmill.remote.Audience
import dk.langkilde.mindmill.remote.FactoryBoard
import dk.langkilde.mindmill.remote.FactoryPermission
import dk.langkilde.mindmill.remote.FactoryRole
import dk.langkilde.mindmill.remote.FactorySharing
import dk.langkilde.mindmill.remote.GuestConnection
import dk.langkilde.mindmill.remote.GuestState
import dk.langkilde.mindmill.remote.JoinProof
import dk.langkilde.mindmill.remote.MindmillLink
import dk.langkilde.mindmill.remote.NetworkInfo
import dk.langkilde.mindmill.remote.PersonSuggestion
import dk.langkilde.mindmill.remote.SharedFactory
import dk.langkilde.mindmill.remote.jsonOf
import dk.langkilde.mindmill.remote.obj
import dk.langkilde.mindmill.remote.objects
import dk.langkilde.mindmill.remote.userMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun stateStatus(s: GuestState?): Status = when (s) {
    GuestState.Admitted -> Status.RUNNING
    GuestState.Connecting, is GuestState.Pending -> Status.WAITING
    is GuestState.Denied, is GuestState.Failed -> Status.FAILED
    else -> Status.IDLE
}

// MARK: Other people's Mindmills (as a guest)

/**
 * Every Mindmill announced on this network, on Home: the phone's own Macs (marked, with a switch), the ones joined
 * before, and new ones to join or, when it's the user's own unpaired Mac, to pair. Nothing shows while none is found.
 */
@Composable
fun NearbyMindmills(nav: Nav) {
    val app = LocalApp.current
    val found by app.guests.found.collectAsState()
    val pairings by app.connection.pairings.collectAsState()
    val saved by app.guests.saved.collectAsState()
    val connections by app.guests.connections.collectAsState()
    LookViaMac()
    val list = NearbyMindmill.of(found, pairings.macs.map { it.fingerprint }.toSet(), pairings.active?.fingerprint, saved.map { it.id }.toSet())
    if (list.isEmpty()) return
    Column {
        SectionTitle("On this network")
        GroupCard {
            list.forEachIndexed { i, n ->
                val l = n.link
                val mac = pairings.macs.firstOrNull { it.isMac(l.fingerprint) }
                val st = connections[l.id]?.state?.collectAsState()?.value
                fun open() {
                    if (st == null || st == GuestState.Idle) app.guests.connect(l)
                    nav.go(Screen.GuestMindmill(l.id))
                }
                ListRow(
                    mac?.macName ?: l.name,
                    subtitle = when (n.kind) {
                        NearbyMindmill.Kind.ACTIVE_MAC -> "Your Mac · this phone uses it"
                        NearbyMindmill.Kind.OWN_MAC -> "Your Mac · paired"
                        NearbyMindmill.Kind.JOINED -> listOfNotNull(l.owner.ifBlank { null }?.let { "$it's" }, st?.title ?: "Not connected").joinToString(" · ")
                        NearbyMindmill.Kind.NEW -> listOfNotNull(l.owner.ifBlank { null }?.let { "$it's Mindmill" }, joiningText(l.joining)).joinToString(" · ")
                    },
                    onClick = when (n.kind) {
                        NearbyMindmill.Kind.ACTIVE_MAC -> null
                        NearbyMindmill.Kind.OWN_MAC -> ({ app.switchMac(l.fingerprint); Unit })
                        NearbyMindmill.Kind.JOINED -> ::open
                        NearbyMindmill.Kind.NEW -> if (l.takesOthers) ::open else null
                    },
                    leading = { IconBadge(Icons.Default.Computer, size = 36.dp) },
                    divider = i < list.lastIndex,
                    trailing = when (n.kind) {
                        NearbyMindmill.Kind.ACTIVE_MAC -> ({ StatusChip("Yours", Status.RUNNING) })
                        NearbyMindmill.Kind.JOINED -> ({ StatusChip(if (st == GuestState.Admitted) "Connected" else if (st is GuestState.Pending) "Waiting" else "Off", stateStatus(st)) })
                        else -> null
                    },
                    below = when (n.kind) {
                        NearbyMindmill.Kind.OWN_MAC -> ({ OutlinedButton(onClick = { app.switchMac(l.fingerprint); Unit }) { Text("Switch to it") } })
                        NearbyMindmill.Kind.NEW -> ({
                            ChipFlow {
                                if (l.takesOthers) Button(onClick = ::open) { Text("Join") }
                                OutlinedButton(onClick = { nav.go(Screen.PairMac(l.name, l.hosts, l.port, l.fingerprint)) }) { Text("It's my Mac: pair") }
                            }
                        })
                        else -> null
                    },
                )
            }
        }
    }
}

/** A spinner for the first seconds of looking (and while the tailnet is asked); only then [empty], if still nothing. */
@Composable
fun SearchingThenEmpty(empty: String) {
    val app = LocalApp.current
    val searching by app.guests.searching.collectAsState()
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        app.guests.searchTailnet()
        delay(12_000)
        waited = true
    }
    if (searching || !waited) {
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("Looking on Wi-Fi and Tailscale…", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
        }
    } else {
        EmptyState(empty)
    }
}

/** While shown and connected: asks the Mac every minute for the Mindmills on its network and tailnet. */
@Composable
fun LookViaMac() {
    val app = LocalApp.current
    val connected = app.connection.state.collectAsState().value is ConnectionState.Connected
    LaunchedEffect(connected) {
        while (connected) {
            app.lookViaMac()
            delay(60_000)
        }
    }
}

/**
 * Finding a Mindmill by its Tailscale name or address, where nothing is announced: the phone asks that machine
 * directly and hands back what it found.
 */
@Composable
fun FindByName(button: String, onFound: (MindmillLink) -> Unit) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    OutlinedTextField(text, { text = it; problem = null }, label = { Text("Tailscale name or address") },
        placeholder = { Text("studio-mac") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
    ChipFlow(Modifier.padding(top = 8.dp)) {
        Button(enabled = text.isNotBlank() && !busy, onClick = {
            val target = MindmillProbe.parseTarget(text)
            if (target == null) {
                problem = "Type a machine name like studio-mac, or an address like 100.101.102.103."
                return@Button
            }
            busy = true
            scope.launch {
                MindmillProbe.ask(target.first, target.second)
                    .onSuccess { onFound(it) }
                    .onFailure { problem = it.message ?: "Nothing answered." }
                busy = false
            }
        }) { Text(if (busy) "Looking…" else button) }
    }
}

/** What a nearby Mindmill's announcement says about letting others in. */
fun joiningText(joining: String?): String? = when (joining) {
    "off" -> "doesn't take other Mindmills now"
    "ask" -> "asks its owner to let you in"
    "teamOrAsk" -> "lets its team in, asks for others"
    "teamOnly" -> "only its team"
    "anyone" -> "lets anyone in"
    else -> null
}

/** Mindmills nearby and joined before, joining one by an invite link, and the name others see. */
@Composable
fun OtherMindmillsScreen(nav: Nav, invite: String?) {
    val app = LocalApp.current
    val settings by app.settings.collectAsState()
    val saved by app.guests.saved.collectAsState()
    val nearby by app.guests.nearby.collectAsState()
    val connections by app.guests.connections.collectAsState()
    var name by rememberSaveable { mutableStateOf(settings.personName) }
    var email by rememberSaveable { mutableStateOf(settings.personEmail) }
    var link by rememberSaveable { mutableStateOf(invite.orEmpty()) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { app.guests.startBrowsing() }
    LookViaMac()
    LaunchedEffect(invite) {
        if (invite != null) app.guests.openInvite(invite)?.let { nav.go(Screen.GuestMindmill(it.id)) }
    }
    val all = saved + nearby.filter { n -> saved.none { it.id == n.id } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionTitle("You")
            GroupCard {
                OutlinedTextField(name, { name = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                OutlinedTextField(email, { email = it }, label = { Text("Your email") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                ChipFlow(Modifier.padding(bottom = 8.dp)) {
                    OutlinedButton(onClick = { app.updateSettings { it.copy(personName = name.trim(), personEmail = email.trim().lowercase()) } },
                        enabled = name.trim() != settings.personName || email.trim().lowercase() != settings.personEmail) { Text("Save") }
                }
                app.personWords()?.let {
                    Text("Your key: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            Text("Other people's Mindmills see this name when you join them. No account is involved: the phone made a key of its own.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
        item { SectionTitle("Mindmills") }
        if (all.isEmpty()) item { SearchingThenEmpty("None found yet. Mindmills on the same Wi-Fi or your Tailscale show here when their owners share them; or open an invite link.") }
        items(all, key = { it.id }) { l ->
            val c = connections[l.id]
            val st = c?.state?.collectAsState()?.value
            ListRow(
                l.name,
                subtitle = listOf(l.owner.ifBlank { null }, if (st == null) (if (l in nearby && saved.none { it.id == l.id }) listOfNotNull("Nearby", joiningText(l.joining)).joinToString(", ") else "Not connected") else st.title)
                    .filterNotNull().joinToString(" · "),
                onClick = {
                    if (c == null || st == GuestState.Idle) app.guests.connect(l)
                    nav.go(Screen.GuestMindmill(l.id))
                },
                leading = { IconBadge(Icons.Default.Computer, size = 36.dp) },
                trailing = { StatusChip(if (st == GuestState.Admitted) "Connected" else if (st is GuestState.Pending) "Waiting" else "Off", stateStatus(st)) },
            )
        }
        item {
            SectionTitle("Find by name")
            Text("On Tailscale nothing is announced. Type the other machine's name to find its Mindmill.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            FindByName("Find") { l ->
                app.guests.connect(l)
                nav.go(Screen.GuestMindmill(l.id))
            }
        }
        item {
            SectionTitle("Invite link")
            OutlinedTextField(link, { link = it; problem = null }, label = { Text("mindmill://join?…") }, modifier = Modifier.fillMaxWidth())
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
            ChipFlow(Modifier.padding(top = 8.dp)) {
                Button(onClick = {
                    val l = app.guests.openInvite(link)
                    if (l == null) problem = "That isn't a Mindmill invite link. It starts with mindmill://join." else nav.go(Screen.GuestMindmill(l.id))
                }, enabled = link.isNotBlank()) { Text("Connect") }
            }
        }
    }
}

/** Someone else's Mindmill: whose it is, the connection, and the factories it shares with you. */
@Composable
fun GuestMindmillScreen(nav: Nav, id: String) {
    val app = LocalApp.current
    val connections by app.guests.connections.collectAsState()
    val c = connections[id]
    if (c == null) {
        val link = app.guests.all().firstOrNull { it.id == id }
        Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
            if (link == null) EmptyState("That Mindmill is gone.")
            else {
                Text("${link.owner.ifBlank { "Someone" }}'s Mindmill on ${link.name}. Not yours.", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = { app.guests.connect(link) }, modifier = Modifier.padding(top = 12.dp)) { Text("Connect") }
            }
        }
        return
    }
    val state by c.state.collectAsState()
    val welcome by c.welcome.collectAsState()
    val factories by c.factories.collectAsState()
    val link by c.link.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(top = 8.dp)) {
                Text(link.name, style = MaterialTheme.typography.headlineSmall)
                val owner = welcome?.ownerName?.ifBlank { null } ?: link.owner.ifBlank { null }
                Text(if (welcome?.youAreOwner == true) "${owner ?: "Its owner"} marked you as the owner: you may do everything"
                    else "${owner?.let { "$it's" } ?: "Someone else's"} Mindmill · not yours",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                StatusChip(state.title, stateStatus(state), Modifier.padding(top = 8.dp))
                welcome?.ownerWords?.takeIf { it.isNotBlank() }?.let {
                    Text("Their key: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                }
                ChipFlow(Modifier.padding(top = 10.dp)) {
                    when (state) {
                        GuestState.Admitted, GuestState.Connecting, is GuestState.Pending -> OutlinedButton(onClick = { c.disconnect() }) { Text("Disconnect") }
                        else -> Button(onClick = { app.guests.connect(link) }) { Text("Connect") }
                    }
                    if (app.guests.isSaved(id)) TextButton(onClick = { app.guests.forget(id); nav.back() }) { Text("Forget") }
                }
            }
        }
        if (state == GuestState.Admitted) {
            item { SectionTitle("Shared with you") }
            if (factories.isEmpty()) item { EmptyState("Nothing shared with you yet.", icon = Icons.Default.Lock) }
            items(factories, key = { it.id }) { f ->
                ListRow(f.name, subtitle = "${factoryStatusTitle(f.status)} · you: ${f.role}",
                    onClick = { nav.go(Screen.GuestFactory(id, f.id, f.name)) },
                    leading = { IconBadge(sectionIcon("factories"), size = 36.dp) },
                    trailing = { if (f.questions.isNotEmpty() && f.may(FactoryPermission.ANSWER)) StatusChip("${f.questions.size}", Status.NEEDS_YOU) })
            }
        }
    }
}

/** A factory on someone else's Mindmill: who runs it, its questions and board, and only the controls the owner allows. */
@Composable
fun GuestFactoryScreen(nav: Nav, mindmill: String, factoryId: String) {
    val app = LocalApp.current
    val c = app.guests.connections.collectAsState().value[mindmill]
    val factories = c?.factories?.collectAsState()?.value.orEmpty()
    val f = factories.firstOrNull { it.id == factoryId }
    if (c == null || f == null) {
        EmptyState("Not shared with you now: the factory is gone, its owner stopped sharing it, or you aren't connected.")
        return
    }
    val welcome by c.welcome.collectAsState()
    val link by c.link.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(factoryId) { while (true) { delay(30_000); tick++ } }
    val (board, reload) = rememberLoad(mindmill, factoryId, f.status, trigger = tick) {
        if (!f.may(FactoryPermission.VIEW)) null
        else c.run("factory.board", jsonOf("factory" to factoryId)).let { FactoryBoard.parse(it.data) }
    }
    fun run(action: String, params: kotlinx.serialization.json.JsonObject) {
        problem = null
        scope.launch {
            try { c.run(action, params); app.done("Done.") } catch (e: Exception) { problem = e.userMessage() }
            reload()
        }
    }
    val key = jsonOf("factory" to f.id)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        val owner = welcome?.ownerName?.ifBlank { null } ?: link.owner.ifBlank { "someone else" }
        Text("Runs on ${link.name} · $owner's · you're ${if (welcome?.youAreOwner == true) "the owner" else f.role}",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        StatusChip(factoryStatusTitle(f.status), if (f.running) Status.RUNNING else Status.IDLE, Modifier.padding(top = 8.dp))
        if (f.may(FactoryPermission.CONTROL)) {
            ChipFlow(Modifier.padding(top = 8.dp)) {
                when (f.status) {
                    "running" -> { OutlinedButton(onClick = { run("factory.pause", key) }) { Text("Pause") }; OutlinedButton(onClick = { run("factory.stop", key) }) { Text("Stop") } }
                    "paused" -> { Button(onClick = { run("factory.resume", key) }) { Text("Resume") }; OutlinedButton(onClick = { run("factory.stop", key) }) { Text("Stop") } }
                    "windingDown" -> Unit
                    else -> Button(onClick = { run("factory.start", key) }) { Text("Start") }
                }
            }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
        if (f.questions.isNotEmpty()) {
            SectionTitle("Questions · ${f.questions.size}")
            f.questions.forEach { q ->
                GroupCard(Modifier.padding(bottom = 8.dp)) {
                    q.workItem?.let { Text("#$it", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp)) }
                    Text(q.text, modifier = Modifier.padding(vertical = 6.dp))
                    if (f.may(FactoryPermission.ANSWER)) ChipFlow(Modifier.padding(bottom = 8.dp)) {
                        q.options.forEach { o ->
                            OutlinedButton(onClick = { run("factory.answer", jsonOf("question" to q.id, "answer" to o)) }) { Text(o.removeSuffix(" (Recommended)")) }
                        }
                        TextButton(onClick = { run("factory.question.skip", jsonOf("question" to q.id)) }) { Text("Let it decide") }
                    }
                }
            }
        }
        if (!f.may(FactoryPermission.VIEW)) {
            Text("You may only see that this factory exists.", modifier = Modifier.padding(top = 12.dp))
        } else {
            LoadStatus(board, reload)
            board.value?.let { b ->
                Text(b.summary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                SectionTitle("Board")
                BoardList(b) {}
            }
        }
    }
}

// MARK: The phone's own Mac: who may join, people, sharing

/** On the phone's Mac: who may connect from their own Mindmill, people waiting to join, and the people it knows. */
@Composable
fun NetworkScreen(nav: Nav) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        app.events.collect { if (it.name == "network.changed") tick++ }
    }
    val (state, reload) = rememberLoad(trigger = tick) { NetworkInfo.parse(app.call("network.get")) }
    fun act(method: String, params: kotlinx.serialization.json.JsonObject) {
        scope.launch {
            try { app.call(method, params) } catch (e: Exception) { app.done(e.userMessage(), error = true) }
            reload()
        }
    }
    val n = state.value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { LoadStatus(state, reload) }
        if (n != null) {
            item {
                SectionTitle("Other people's Mindmills")
                ChoiceField("Who may connect", n.joining, n.joiningChoices) { act("network.save", jsonOf("joining" to it)) }
                Text("Your phones always have full access. Others only get what you share with them, factory by factory. Your key: ${n.ownerWords}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            if (n.requests.isNotEmpty()) {
                item { SectionTitle("Waiting to join") }
                items(n.requests, key = { it.id }) { r ->
                    GroupCard(Modifier.padding(bottom = 8.dp)) {
                        Text("${r.name.ifBlank { "Someone" }} wants to join", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                        Text(listOf(r.email, if (r.device.isBlank()) "" else "from ${r.device}").filter { it.isNotBlank() }.joinToString(" · "),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Their key: ${r.words}${if (r.waiting) "" else " · not connected now"}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ChipFlow(Modifier.padding(vertical = 8.dp)) {
                            Button(onClick = { act("network.decide", jsonOf("request" to r.id, "decision" to "allow")) }) { Text("Allow") }
                            OutlinedButton(onClick = { act("network.decide", jsonOf("request" to r.id, "decision" to "deny")) }) { Text("Deny") }
                            TextButton(onClick = { act("network.decide", jsonOf("request" to r.id, "decision" to "owner")) }) { Text("It's me") }
                            TextButton(onClick = { act("network.decide", jsonOf("request" to r.id, "decision" to "block")) }) { Text("Block") }
                        }
                    }
                }
            }
            item { SectionTitle("People") }
            if (n.people.isEmpty()) item { EmptyState("Nobody has joined yet.", icon = Icons.Default.Group) }
            items(n.people, key = { it.id }) { p ->
                var menu by remember { mutableStateOf(false) }
                ListRow(
                    p.name.ifBlank { "Unnamed" },
                    subtitle = listOf(p.email, if (p.connected.isNotEmpty()) "connected from ${p.connected.joinToString()}" else p.devices.joinToString(),
                        when (p.status) { "owner" -> "you"; "blocked" -> "blocked"; else -> "" }).filter { it.isNotBlank() }.joinToString(" · "),
                    leading = { IconBadge(Icons.Default.Person, size = 36.dp) },
                    trailing = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.Settings, contentDescription = "Change ${p.name}") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Allowed") }, onClick = { menu = false; act("network.person", jsonOf("id" to p.id, "status" to "approved")) })
                                DropdownMenuItem(text = { Text("It's me (full access)") }, onClick = { menu = false; act("network.person", jsonOf("id" to p.id, "status" to "owner")) })
                                DropdownMenuItem(text = { Text("Block") }, onClick = { menu = false; act("network.person", jsonOf("id" to p.id, "status" to "blocked")) })
                                DropdownMenuItem(text = { Text("Forget") }, onClick = { menu = false; act("network.person", jsonOf("id" to p.id, "forget" to true)) })
                            }
                        }
                    },
                )
            }
        }
    }
}

/** On the phone's Mac: who else may see and use one factory, and what they may do. */
@Composable
fun FactorySharingScreen(nav: Nav, id: String) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf<FactorySharing?>(null) }
    var people by remember { mutableStateOf<List<NetworkInfo.Person>>(emptyList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<PersonSuggestion>>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        runCatching { app.call("factory.sharing.get", jsonOf("id" to id)) }
            .onSuccess { r ->
                sharing = FactorySharing.parse(r.obj("sharing"))
                people = NetworkInfo.parse(jsonOf("people" to r.objects("people"))).people
            }
            .onFailure { problem = it.userMessage() }
    }
    LaunchedEffect(query) {
        if (query.isBlank()) { found = emptyList(); return@LaunchedEffect }
        delay(250)
        found = runCatching { app.call("network.suggest", jsonOf("query" to query)).objects("people").mapNotNull(PersonSuggestion::parse) }.getOrDefault(emptyList())
    }
    val s = sharing ?: run {
        if (problem != null) ErrorState(problem!!, null) else Text("Loading…", modifier = Modifier.padding(top = 12.dp))
        return
    }
    fun audienceTitle(a: Audience): String = when (a.kind) {
        "person" -> people.firstOrNull { it.id == a.value }?.let { p -> listOf(p.name, p.email).filter { it.isNotBlank() }.joinToString(" · ") }
            ?: "Someone (${a.value?.let { JoinProof.words(it) }})"
        "email" -> a.value.orEmpty()
        "team" -> "Team: ${a.value}"
        "trusted" -> "Everyone you trust"
        else -> "Everyone who may connect"
    }
    fun add(a: Audience) {
        if (s.rules.none { it.who == a }) sharing = s.copy(rules = s.rules + AccessRule(java.util.UUID.randomUUID().toString(), a, FactoryRole.VIEWER.permissions))
        query = ""
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SectionTitle("Who sees it")
        ChipFlow {
            Choice("Private", !s.isOpen) { sharing = s.copy(visibility = "private") }
            Choice("Open on the network", s.isOpen) { sharing = s.copy(visibility = "network") }
        }
        Text(if (s.isOpen) "Listed for everyone who may connect to the Mac; its defaults apply, plus the people below."
            else "Only you and the people named below.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        SectionTitle("People and teams")
        if (s.rules.isEmpty()) Text(if (s.isOpen) "Nobody named; the defaults apply." else "Only you.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        s.rules.forEach { r ->
            var menu by remember(r.id) { mutableStateOf(false) }
            ListRow(audienceTitle(r.who), subtitle = FactoryRole.label(r.permissions) + if (!s.isOpen && !r.who.namesSomeone) " · doesn't count while private" else "",
                trailing = {
                    Box {
                        TextButton(onClick = { menu = true }) { Text("Change") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            FactoryRole.entries.filter { it != FactoryRole.NONE }.forEach { role ->
                                DropdownMenuItem(text = { Text(role.title) }, onClick = {
                                    menu = false
                                    sharing = s.copy(rules = s.rules.map { if (it.id == r.id) it.copy(permissions = role.permissions) else it })
                                })
                            }
                            DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; sharing = s.copy(rules = s.rules.filter { it.id != r.id }) })
                        }
                    }
                })
        }
        OutlinedTextField(query, { query = it }, label = { Text("Add someone by name or email") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        found.filter { f -> s.rules.none { it.who == f.who } }.forEach { f ->
            ListRow(f.name.ifBlank { f.email }, subtitle = f.email, onClick = { add(f.who) }, leading = { IconBadge(Icons.Default.Person, size = 32.dp) })
        }
        ChipFlow(Modifier.padding(top = 8.dp)) {
            if (query.contains('@')) OutlinedButton(onClick = { add(Audience("email", query.trim().lowercase())) }) { Text("Add ${query.trim()}") }
            OutlinedButton(onClick = { add(Audience.TRUSTED) }, enabled = s.rules.none { it.who == Audience.TRUSTED }) { Text("Everyone you trust") }
            OutlinedButton(onClick = { add(Audience.EVERYONE) }, enabled = s.rules.none { it.who == Audience.EVERYONE }) { Text("Everyone") }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
        ChipFlow(Modifier.padding(top = 16.dp)) {
            Button(onClick = {
                scope.launch {
                    try {
                        app.call("factory.sharing.save", jsonOf("id" to id, "sharing" to s.toJson()))
                        app.done("Saved who may use it.")
                        nav.back()
                    } catch (e: Exception) { problem = e.userMessage() }
                }
            }) { Text("Save") }
        }
    }
}
