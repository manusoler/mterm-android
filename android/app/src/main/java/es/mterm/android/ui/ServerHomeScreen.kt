package es.mterm.android.ui

import java.util.Date
import android.text.format.DateFormat
import kotlinx.coroutines.delay
import android.os.SystemClock
import kotlinx.coroutines.flow.drop
import es.mterm.android.session.NetworkWatcher
import android.widget.Toast
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.mterm.android.MtermApp
import es.mterm.android.core.MtermException
import es.mterm.android.data.Agent
import es.mterm.android.data.SessionInfo
import es.mterm.android.session.Target
import es.mterm.android.session.TerminalSession
import es.mterm.android.session.connectFailure
import es.mterm.android.session.friendlyError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface HomeState {
    data object Loading : HomeState
    data class UnknownHost(val fingerprint: String) : HomeState
    data class ChangedHost(val fingerprint: String) : HomeState
    data object AuthRejected : HomeState
    data class Error(val message: String) : HomeState
    /** `version == null`: sin mterm en el servidor (solo shell). */
    data class Ready(
        val version: String?, val sessions: List<SessionInfo>, val agents: List<Agent>, val warning: String? = null,
        val loadedAt: Long = System.currentTimeMillis(),
    ) : HomeState
}

/** «hace 5 min» desde un instante en ms (`null` si no se sabe). */
fun ago(sinceMs: Long, now: Long = System.currentTimeMillis()): String? {
    if (sinceMs <= 0) return null
    val min = (now - sinceMs).coerceAtLeast(0) / 60_000
    return when {
        min < 1 -> "ahora"
        min < 60 -> "hace $min min"
        min < 48 * 60 -> "hace ${min / 60} h"
        else -> "hace ${min / (24 * 60)} días"
    }
}

/** Lo mínimo que se ve «Conectando…» antes de un error, para que un reintento se note. */
private const val MIN_ATTEMPT_MS = 600L

/** Última página cargada de cada servidor: al volver se ve al momento y se refresca encima. */
private val lastHome = HashMap<String, HomeState.Ready>()

@Composable
fun ServerHomeScreen(nav: Nav, id: String) {
    val app = MtermApp.instance
    val context = LocalContext.current
    // Borrado: volver (una vez; durante la transición de salida esta pantalla aún se compone).
    val server = app.servers.get(id) ?: run { if ((nav.top as? Screen.ServerHome)?.id == id) nav.pop(); return }
    var state by remember { mutableStateOf<HomeState>(lastHome[id] ?: HomeState.Loading) }
    var reload by remember { mutableIntStateOf(0) }
    // Al volver a la app (otra app, pantalla apagada) las sesiones y agentes pueden haber cambiado.
    var resumedOnce by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (resumedOnce) reload++ else resumedOnce = true }
    var refreshing by remember { mutableStateOf(false) }
    var accept by remember { mutableStateOf<String?>(null) }
    var askSession by remember { mutableStateOf(false) }
    var askPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Outcome?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        if (state !is HomeState.Ready) state = HomeState.Loading else refreshing = true
        val started = SystemClock.uptimeMillis()
        val next = try {
            // Recién salidos de una terminal: que no cuente como cliente conectado.
            TerminalSession.awaitClosed()
            val remote = app.connections.get(server, accept)
            withContext(Dispatchers.IO) {
                val version = remote.mtermVersion()
                if (version == null) {
                    HomeState.Ready(null, emptyList(), emptyList())
                } else {
                    // Que el daemon no conteste (otra versión de protocolo) no impide usar un shell.
                    try {
                        // Las dos consultas a la vez por la misma conexión: con red móvil
                        // se nota cada ida y vuelta.
                        coroutineScope {
                            val sessions = async { SessionInfo.listFromJson(remote.listSessions()) }
                            val agents = async { Agent.listFromJson(remote.listAgents()) }
                            // Las capacidades del daemon, a la vez y a la caché de la conexión:
                            // la primera terminal ya no las pregunta en serie antes del attach.
                            launch { runCatching { remote.features() } }
                            HomeState.Ready(version, sessions.await(), agents.await())
                        }
                    } catch (e: MtermException) {
                        HomeState.Ready(version, emptyList(), emptyList(), e.message)
                    }
                }
            }
        } catch (e: MtermException) {
            when (e.kind) {
                "hostkey-unknown" -> HomeState.UnknownHost(e.message ?: "")
                "hostkey-changed" -> HomeState.ChangedHost(e.message ?: "")
                "auth" -> HomeState.AuthRejected
                else -> {
                    app.connections.drop(server.id)
                    // Falla un refresco (sin red, servidor caído): no tirar lo que ya se veía.
                    val shown = state as? HomeState.Ready
                    if (shown != null) {
                        val why = friendlyError(e.message) ?: "sin conexión"
                        val at = DateFormat.getTimeFormat(context).format(Date(shown.loadedAt))
                        shown.copy(warning = "No se pudo actualizar ($why): esto es lo que se cargó a las $at.")
                    } else {
                        HomeState.Error(e.message ?: "error")
                    }
                }
            }
        }
        // Un fallo inmediato (conexión rechazada) dejaba la pantalla igual tras «Reintentar»,
        // como si el botón no hiciera nada: que se vea el intento un momento.
        if (next is HomeState.Error) delay(MIN_ATTEMPT_MS - (SystemClock.uptimeMillis() - started))
        state = next
        (state as? HomeState.Ready)?.let { lastHome[id] = it } ?: lastHome.remove(id)
        refreshing = false
    }

    // Vuelve la red (o cambia): refrescar sin esperar a que se pulse Actualizar.
    LaunchedEffect(Unit) { NetworkWatcher.changes.drop(1).collect { reload++ } }

    Scaffold(topBar = {
        BackBar(server.label, nav) {
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, "Actualizar") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // Recargando con la lista a la vista: una barra fina, sin tapar nada.
            if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = MtermColors.accent)
            when (val s = state) {
                HomeState.Loading -> Centered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Conectando con ${server.address}…")
                }
                is HomeState.UnknownHost -> HostKeyDialog(server.host, s.fingerprint, onAccept = {
                    accept = s.fingerprint
                    reload++
                }, onCancel = { nav.pop() })
                is HomeState.ChangedHost -> HostKeyChangedDialog(server.host, s.fingerprint) { nav.pop() }
                HomeState.AuthRejected -> Centered {
                    Text("El servidor no acepta la clave del móvil", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text("Añade la clave pública del móvil a ~/.ssh/authorized_keys de ${server.user} en ${server.host}.", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { nav.push(Screen.Key) }) { Text("Ver la clave del móvil") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { askPassword = true }) { Text("Instalarla con la contraseña") }
                }
                is HomeState.Error -> Centered {
                    Text("No se pudo conectar", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    val friendly = friendlyError(s.message)
                    if (friendly != null) {
                        Text(friendly.replaceFirstChar { it.uppercase() } + ".", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                    }
                    // El detalle técnico, por si hace falta buscarlo (si no dice lo mismo que la frase).
                    if (friendly == null || !s.message.contains(friendly.removePrefix("el servidor "), ignoreCase = true)) {
                        Text(s.message, style = CodeText, textAlign = TextAlign.Center, color = MtermColors.muted)
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { reload++ }) { Text("Reintentar") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { nav.push(Screen.EditServer(server.id)) }) { Text("Editar servidor") }
                }
                is HomeState.Ready -> ReadyContent(
                    s,
                    onSession = { nav.openTerminal(server, Target.Mterm(it)) },
                    onAgent = { nav.openTerminal(server, Target.Mterm(it.session), it.pane) },
                    onNewSession = { askSession = true },
                    onShell = { nav.openTerminal(server, Target.Shell) },
                )
            }
        }
    }

    if (askSession) {
        // Un nombre que ya existe abre esa sesión (con sus agentes y procesos): decirlo antes.
        val existing = (state as? HomeState.Ready)?.sessions.orEmpty().map { it.name }.toSet()
        TextPrompt("Nueva sesión", "Nombre", confirm = "Abrir",
            note = { name -> "Ya existe: se abrirá esa sesión, no una nueva.".takeIf { name.trim() in existing } },
            confirmFor = { name -> if (name.trim() in existing) "Abrir la existente" else "Abrir" },
            onDone = {
            askSession = false
            nav.openTerminal(server, Target.Mterm(it.trim()))
        }, onCancel = { askSession = false })
    }
    if (askPassword) {
        TextPrompt(
            "Instalar la clave del móvil", "Contraseña de ${server.user}", password = true, confirm = "Instalar",
            help = "Se usa una sola vez para añadir la clave a authorized_keys; no se guarda.",
            onDone = { pw ->
                askPassword = false
                busy = "Instalando la clave en ${server.label}…"
                scope.launch {
                    val msg = try {
                        val r = app.connections.withPassword(server, pw, accept)
                        withContext(Dispatchers.IO) {
                            r.use { it.installKey(app.deviceKey.publicLine(app.settings.restrictedKey)) }
                        }
                        reload++
                        Outcome(true, "Clave instalada", "Desde ahora el móvil entra en ${server.label} con su clave, sin contraseña.")
                    } catch (e: MtermException) {
                        if (e.kind == "auth") Outcome(false, "Contraseña rechazada", "O el servidor no admite entrar con contraseña.")
                        else Outcome.failed("No se pudo instalar", connectFailure(e.kind, e.message, server.label))
                    }
                    busy = null
                    result = msg
                }
            },
            onCancel = { askPassword = false },
        )
    }
    busy?.let { BusyDialog(it) }
    result?.let { ResultDialog(it) { result = null } }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = ScreenMargin, vertical = 24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        // Los textos de varias líneas, centrados como el resto. Ojo: un Text con `style`
        // propio no hereda este centrado y tiene que pedirlo él (textAlign).
        ProvideTextStyle(LocalTextStyle.current.copy(textAlign = TextAlign.Center)) { content() }
    }
}

@Composable
private fun ReadyContent(
    s: HomeState.Ready,
    onSession: (String) -> Unit,
    onAgent: (Agent) -> Unit,
    onNewSession: () -> Unit,
    onShell: () -> Unit,
) {
    LazyColumn(Modifier.readableWidth(), contentPadding = PaddingValues(horizontal = ScreenMargin, vertical = 12.dp)) {
        item {
            Text(s.version?.let { "$it en el servidor" } ?: "Sin mterm: solo shell SSH (las sesiones no sobreviven a desconexiones)", color = MtermColors.muted)
            s.warning?.let { Text(it, color = MtermColors.yellow) }
            Spacer(Modifier.height(12.dp))
            // Con letra grande los botones bajan a otra línea en vez de partir su texto.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.version != null) {
                    Button(onClick = onNewSession) {
                        Icon(Icons.Default.Add, null)
                        Spacer(Modifier.width(4.dp))
                        Text("Nueva sesión")
                    }
                }
                OutlinedButton(onClick = onShell) {
                    Icon(Icons.Default.Terminal, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Shell SSH")
                }
            }
        }
        if (s.agents.isNotEmpty()) {
            item { Section("Agentes") }
            // distinctBy: una clave repetida (daemon roto o malicioso) cerraría la app.
            items(s.agents.distinctBy { "a${it.session}/${it.pane}" }, key = { "a${it.session}/${it.pane}" }) { a ->
                Card(Modifier.fillMaxWidth().padding(vertical = CardGap).clickable { onAgent(a) }, colors = mtermCardColors()) {
                    Row(Modifier.padding(CardPadding), verticalAlignment = Alignment.CenterVertically) {
                        // El glifo es adorno: el estado va también en palabras, que es lo que lee TalkBack.
                        Text(a.icon, color = agentColor(a.state), style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${a.profile} · ${a.projectName}", style = MaterialTheme.typography.titleMedium)
                            Text(a.detail ?: a.label, color = agentColor(a.state), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            // Cuánto lleva así: para ver qué agente lleva más rato esperando.
                            // Con detalle, el estado («te necesita») se dice aquí; sin él, ya es la línea de arriba.
                            val state = if (a.detail != null) "${a.label} · " else ""
                            SupportingText("${state}sesión ${a.session}${a.branch?.let { " · $it" } ?: ""}${ago(a.sinceMs)?.let { " · $it" } ?: ""}")
                        }
                    }
                }
            }
        }
        if (s.version != null) {
            item { Section("Sesiones") }
            if (s.sessions.isEmpty()) item { SupportingText("Ninguna todavía: crea una con «Nueva sesión».") }
            items(s.sessions.distinctBy { it.name }, key = { "s${it.name}" }) { ses ->
                Card(Modifier.fillMaxWidth().padding(vertical = CardGap).clickable { onSession(ses.name) }, colors = mtermCardColors()) {
                    Column(Modifier.padding(CardPadding)) {
                        Text(ses.name, style = MaterialTheme.typography.titleMedium)
                        SupportingText(
                            "${plural(ses.tabs, "pestaña", "pestañas")} · ${plural(ses.panes, "pane", "panes")} · " +
                                plural(ses.clients, "cliente conectado", "clientes conectados"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    SectionTitle(title, Modifier.padding(top = 16.dp, bottom = 4.dp))
}

/** «1 pestaña», «2 pestañas». */
fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
