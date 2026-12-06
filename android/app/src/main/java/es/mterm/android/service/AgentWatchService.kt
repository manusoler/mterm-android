package es.mterm.android.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import es.mterm.android.Foreground
import es.mterm.android.MtermApp
import es.mterm.android.R
import es.mterm.android.core.MtermException
import es.mterm.android.data.Agent
import es.mterm.android.data.Server
import es.mterm.android.session.NetworkWatcher
import es.mterm.android.session.Target
import es.mterm.android.ui.MainActivity
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Vigila los agentes de los servidores con avisos activados y lanza una
 * notificación cuando uno pasa a necesitarte (o termina con error).
 *
 * Servicio en primer plano: Android mata pronto las conexiones de una app en
 * segundo plano. Con un daemon que sabe (`watch-agents`, ADR 0019 de mterm)
 * recibe cada cambio al momento por un canal abierto; con uno anterior,
 * consulta `ListAgents` cada pocos segundos por la conexión SSH ya abierta.
 */
class AgentWatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    /** Último estado visto de cada agente: "servidor/sesión/pane" → estado. */
    private val last = HashMap<String, String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels(this)
        val watched = MtermApp.instance.servers.servers.value.filter { it.notify }
        if (watched.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, ONGOING_ID, ongoing(watched.size),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (!started) {
            started = true
            scope.launch { loop() }
        }
        return START_STICKY
    }

    /** Un vigilante por servidor; se añaden y quitan cuando cambia la lista (sin sondearla). */
    private suspend fun loop() {
        val app = MtermApp.instance
        val jobs = HashMap<String, Pair<Server, Job>>()
        app.servers.servers.collect { list ->
            val watched = list.filter { it.notify }.associateBy { it.id }
            if (watched.isEmpty()) {
                jobs.forEach { (id, j) -> j.second.cancel(); forget(id) }
                jobs.clear()
                stopSelf()
                return@collect
            }
            // Quitados o editados (otro host, puerto o usuario): fuera el vigilante viejo.
            jobs.filter { (id, j) -> watched[id] != j.first }.keys.forEach { jobs.remove(it)?.second?.cancel(); forget(it) }
            for ((id, server) in watched) {
                if (jobs[id]?.second?.isActive != true) jobs[id] = server to scope.launch { watch(server) }
            }
        }
    }

    private suspend fun watch(server: Server) {
        val app = MtermApp.instance
        var failures = 0
        var problem = false
        app.connections.hold(server.id)
        try {
            while (currentCoroutineContext().isActive) {
                // La red con la que se intenta: si cambia, lo que se espere ya no vale.
                val net = NetworkWatcher.changes.value
                try {
                    val remote = app.connections.get(server)
                    if (problem) {
                        problem = false
                        NotificationManagerCompat.from(this).cancel(problemTag(server), PROBLEM_ID)
                    }
                    try {
                        remote.watchAgents().use { w ->
                            failures = 0
                            // El plazo del poll es largo: al cancelar (servidor quitado o sin
                            // avisos) se le despierta en vez de esperar a que venza.
                            val netChanged = java.util.concurrent.atomic.AtomicBoolean(false)
                            coroutineScope {
                                // Otra corrutina (otro hilo) que, al cancelarse junto a esta, cierra
                                // el watch: el poll bloqueado vuelve enseguida.
                                val waker = launch { try { awaitCancellation() } finally { w.close() } }
                                // Red nueva (wifi ↔ datos): la conexión de la anterior está muerta
                                // aunque aún no lo sepa (el keepalive tardaría ~45 s): se deja el
                                // poll y se vuelve a conectar ya, como hacen las terminales.
                                val onNet = launch { NetworkWatcher.changes.first { it != net }; netChanged.set(true); w.close() }
                                try {
                                    while (isActive && !netChanged.get()) {
                                        w.poll(POLL_MS)?.let { synchronized(last) { check(server, Agent.listFromJson(it)) } }
                                    }
                                } finally {
                                    waker.cancel()
                                    onNet.cancel()
                                }
                            }
                            if (netChanged.get()) app.connections.drop(server.id)
                        }
                    } catch (e: MtermException) {
                        if (e.kind != "unsupported") throw e
                        // Daemon anterior a `watch-agents`: preguntar de vez en cuando.
                        while (currentCoroutineContext().isActive) {
                            val agents = Agent.listFromJson(remote.listAgents())
                            synchronized(last) { check(server, agents) }
                            failures = 0
                            delay(app.settings.watchInterval * 1000L)
                        }
                    }
                } catch (e: MtermException) {
                    // Cancelado a medio poll (el watch ya cerrado): la conexión es compartida y
                    // está bien, no hay que tirarla.
                    currentCoroutineContext().ensureActive()
                    app.connections.drop(server.id)
                    if (e.kind == "hostkey-changed" || e.kind == "hostkey-unknown" || e.kind == "auth") {
                        // Esto no se arregla solo: decirlo (una vez) en vez de dejar de avisar en
                        // silencio, y volver a probar en cuanto la app se conecte a ese servidor
                        // (huella aceptada, clave instalada) o, si no, de tarde en tarde.
                        if (!problem) problem = notifyProblem(server, e.kind)
                        withTimeoutOrNull(5 * 60_000L) { app.connections.opened.first { it == server.id } }
                    } else {
                        // Sin red o servidor caído: conexión nueva tras una espera creciente, o en
                        // cuanto vuelva o cambie la red (al salir del metro, el aviso no puede
                        // esperar al siguiente reintento).
                        failures++
                        val changed = withTimeoutOrNull(minOf(60_000L, 2_000L shl minOf(failures, 5))) {
                            NetworkWatcher.changes.first { it != net }
                        }
                        if (changed != null) failures = 0
                    }
                }
            }
        } finally {
            app.connections.release(server.id)
            // Servidor quitado o sin avisos: su problema ya no viene a cuento.
            if (problem) NotificationManagerCompat.from(this).cancel(problemTag(server), PROBLEM_ID)
        }
    }

    private fun problemTag(server: Server) = "problem-" + tag(server.id)

    /** No se puede vigilar [server] hasta que el usuario haga algo (huella, clave). */
    /** `false` si no se avisa (la app está a la vista: el usuario ya lo ve allí). */
    private fun notifyProblem(server: Server, kind: String): Boolean {
        if (Foreground.value) return false
        val text = when (kind) {
            "hostkey-changed" -> "Su huella ha cambiado. Ábrelo en la app para revisarla antes de fiarte."
            "hostkey-unknown" -> "Su huella aún no está confirmada. Ábrelo en la app para aceptarla."
            else -> "Rechaza la clave del móvil. Ábrelo en la app para instalarla."
        }
        // Abre la ficha de ese servidor, donde se arregla (huella, clave).
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_SERVER, server.id)
            .putExtra(MainActivity.EXTRA_TOKEN, MainActivity.openToken(this))
        // Canal propio y sin prisa: es un problema de configuración, no un agente esperando.
        val n = NotificationCompat.Builder(this, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_mterm)
            .setContentTitle("No se vigilan los agentes de ${server.label}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(this, problemTag(server).hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAllowSystemGeneratedContextualActions(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return runCatching { NotificationManagerCompat.from(this).notify(problemTag(server), PROBLEM_ID, n) }.isSuccess
    }

    private fun check(server: Server, agents: List<Agent>) {
        val seen = HashSet<String>()
        for (a in agents) {
            val key = "${server.id}/${a.session}/${a.pane}"
            seen += key
            val before = last.put(key, a.state)
            val alert = a.state == "needs-input" || a.state == "error"
            if (alert && before != a.state && !isVisible(server, a)) notify(server, a, key)
            // Solo si tenía aviso (o no se sabe: recién arrancado el proceso, puede quedar
            // uno de antes): cada cancelación es una llamada al sistema y un SHA-256.
            if (!alert && (before == null || before == "needs-input" || before == "error")) NotificationManagerCompat.from(this).cancel(tag(key), ALERT_ID)
        }
        // Los que ya no están (agente cerrado, pane o sesión que desaparece): su aviso, fuera.
        forget(server.id) { it !in seen }
    }

    /** Olvida (y retira el aviso de) los agentes de ese servidor que cumplan [which]. */
    private fun forget(serverId: String, which: (String) -> Boolean = { true }) {
        synchronized(last) {
            val gone = last.keys.filter { it.startsWith("$serverId/") && which(it) }
            gone.forEach {
                last.remove(it)
                NotificationManagerCompat.from(this).cancel(tag(it), ALERT_ID)
            }
            // Lo que se sabe ahora de ese servidor, para la lista (tras cada consulta pasa por aquí).
            val n = last.count { (k, v) -> k.startsWith("$serverId/") && v == "needs-input" }
            waiting.update { if (n > 0) it + (serverId to n) else it - serverId }
        }
    }

    /**
     * Etiqueta del aviso: un resumen de servidor/sesión/pane, que las apps con acceso a las
     * notificaciones ven la etiqueta y el id del servidor no les incumbe.
     */
    private fun tag(key: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }

    /** No avisar de lo que el usuario ya tiene delante. */
    private fun isVisible(server: Server, a: Agent): Boolean {
        if (!Foreground.value) return false
        val t = MainActivity.visibleTerminal() ?: return false
        return t.server.id == server.id && t.target == Target.Mterm(a.session) && t.layout.value?.focus == a.pane
    }

    private fun notify(server: Server, a: Agent, key: String) {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_SERVER, server.id)
            .putExtra(MainActivity.EXTRA_SESSION, a.session)
            .putExtra(MainActivity.EXTRA_PANE, a.pane)
            .putExtra(MainActivity.EXTRA_TOKEN, MainActivity.openToken(this))
        val pi = PendingIntent.getActivity(this, key.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = if (a.state == "error") "${a.profile} terminó con error" else "${a.profile} te necesita"
        // Con el móvil bloqueado, por defecto solo que hay un aviso y de qué servidor: la
        // pregunta del agente puede llevar rutas, nombres de proyecto o código.
        val public = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_mterm)
            .setContentTitle("Un agente te necesita · ${server.label}")
            .setContentIntent(pi)
            .build()
        val n = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setVisibility(if (MtermApp.instance.settings.lockScreenDetail) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setSmallIcon(R.drawable.ic_stat_mterm)
            .setContentTitle("$title · ${server.label}")
            .setContentText(a.detail ?: "${a.projectName} (sesión ${a.session})")
            .setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(a.detail, "${a.projectName} · sesión ${a.session}").joinToString("\n")))
            .setContentIntent(pi)
            // Grupo propio (sin resumen): el sistema no los mete con la de vigilancia en un
            // grupo automático cuyo toque abre la app en vez del pane de cada aviso.
            .setGroup(GROUP_ALERTS)
            // Sin acciones que añade el sistema: «NOTAS.md» no es un enlace a una web.
            .setAllowSystemGeneratedContextualActions(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(this).notify(tag(key), ALERT_ID, n) }
    }

    private fun ongoing(count: Int) = NotificationCompat.Builder(this, CHANNEL_SERVICE)
        .setSmallIcon(R.drawable.ic_stat_mterm)
        .setContentTitle("Vigilando agentes")
        .setContentText("$count ${if (count == 1) "servidor" else "servidores"}")
        .setOngoing(true)
        .setGroup(GROUP_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onDestroy() {
        waiting.value = emptyMap()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Agentes que esperan al usuario, por servidor vigilado (id → cuántos). */
        val waiting = MutableStateFlow<Map<String, Int>>(emptyMap())

        private const val CHANNEL_ALERTS = "agents"
        private const val CHANNEL_SERVICE = "watch"
        private const val CHANNEL_PROBLEMS = "watch-problems"
        private const val GROUP_ALERTS = "es.mterm.android.agents"
        private const val GROUP_SERVICE = "es.mterm.android.watch"
        private const val ONGOING_ID = 1
        private const val ALERT_ID = 2
        private const val PROBLEM_ID = 3
        /** Solo es el plazo hasta volver a comprobar si se ha cancelado: [AgentWatch.close] lo despierta antes. */
        private const val POLL_MS = 60_000

        /**
         * Arranca o para el servicio según haya servidores con avisos. Sin
         * permiso para notificar no arranca: vigilaría sin poder avisar.
         */
        fun sync(context: Context) {
            val any = MtermApp.instance.servers.servers.value.any { it.notify } &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            val intent = Intent(context, AgentWatchService::class.java)
            if (any) {
                runCatching { context.startForegroundService(intent) }
            } else {
                context.stopService(intent)
            }
        }

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERTS, "Agentes que te necesitan", NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_SERVICE, "Vigilancia de agentes", NotificationManager.IMPORTANCE_MIN))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_PROBLEMS, "Vigilancia parada", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
