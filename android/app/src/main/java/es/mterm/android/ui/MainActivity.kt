package es.mterm.android.ui

import android.content.Intent
import android.content.res.Configuration
import androidx.core.content.edit
import android.os.Bundle
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import es.mterm.android.MtermApp
import es.mterm.android.session.Target

class MainActivity : ComponentActivity() {
    private val nav = Nav()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBars()
        current = this
        setContent {
            MtermTheme {
                Surface(Modifier.fillMaxSize()) {
                    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
                    // Avanzar entra por la derecha y volver, por la izquierda: corto, para que se note
                    // la dirección sin hacer esperar.
                    AnimatedContent(
                        targetState = nav.top to nav.stack.size,
                        transitionSpec = {
                            val forward = targetState.second >= initialState.second
                            val dir = if (forward) 1 else -1
                            (slideInHorizontally(tween(200)) { dir * it / 6 } + fadeIn(tween(200)))
                                .togetherWith(slideOutHorizontally(tween(200)) { -dir * it / 6 } + fadeOut(tween(150)))
                        },
                        contentKey = { it.first },
                        modifier = Modifier.fillMaxSize(),
                        label = "pantalla",
                    ) { (top, _) ->
                        when (val s = top) {
                            Screen.Servers -> ServersScreen(nav)
                            is Screen.EditServer -> EditServerScreen(nav, s.id)
                            is Screen.ServerHome -> ServerHomeScreen(nav, s.id)
                            // Una terminal encima de otra: estado propio, no el de la de debajo.
                            is Screen.Terminal -> key(s.session) { TerminalScreen(nav, s.session) }
                            Screen.Key -> KeyScreen(nav)
                            Screen.Settings -> SettingsScreen(nav)
                        }
                    }
                }
            }
        }
        // Recreada tras morir el proceso: se vuelve a donde se estaba (y el intent, que Android
        // entrega otra vez, ya se atendió la primera vez).
        val saved = savedInstanceState?.getStringArrayList(STATE_NAV)
        if (saved != null) nav.restore(saved) else handleIntent(intent)
    }

    /**
     * El tema de la app es siempre oscuro: iconos claros en la barra de estado aunque el sistema
     * esté en tema claro (con `auto` salían oscuros sobre el fondo oscuro). La de 3 botones, en
     * cambio, sigue al tema del sistema: en el emulador API 35 sus iconos salen oscuros con el
     * sistema en claro pida lo que pida la app (1,6:1 sobre nuestro fondo), así que en claro
     * lleva el velo claro del sistema (7,7:1) y en oscuro, transparente (9,7:1). Se vuelve a
     * aplicar al cambiar el tema del sistema: la actividad no se recrea (`configChanges`
     * incluye `uiMode`).
     */
    private fun applySystemBars() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (night) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                // En API 35 la app no puede dar color a la barra: el fondo claro es el velo de
                // contraste del sistema, que `auto` deja activado.
                SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_NAV, nav.save())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Notificación de un agente: abrir su sesión con su pane enfocado. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // La actividad está exportada (es la del lanzador): cualquier app puede mandarle un
        // intent. Hasta Android 12, leer un extra deserializa el Bundle entero, y uno con una
        // clase que no tenemos lanza una excepción que cerraría la app: se ignora el intent.
        val extras = try {
            val serverId = intent.getStringExtra(EXTRA_SERVER) ?: return
            Triple(serverId, intent.getStringExtra(EXTRA_TOKEN), intent.getStringExtra(EXTRA_SESSION) to intent.getIntExtra(EXTRA_PANE, 0))
        } catch (e: RuntimeException) {
            intent.replaceExtras(null as Bundle?)
            return
        }
        val (serverId, token, rest) = extras
        // Solo vale un intent que venga de nuestros avisos, que llevan el token de esta instalación.
        if (token != openToken(this)) {
            intent.removeExtra(EXTRA_SERVER)
            return
        }
        val session = rest.first
        val pane = rest.second.takeIf { it > 0 }
        intent.removeExtra(EXTRA_SERVER)
        val server = MtermApp.instance.servers.get(serverId) ?: return
        // Sin sesión (aviso de vigilancia parada): a la ficha del servidor, que es donde se arregla.
        if (session == null) {
            if ((nav.top as? Screen.ServerHome)?.id != serverId) nav.push(Screen.ServerHome(serverId))
            return
        }
        // Ya abierta (a la vista o debajo): subirla en vez de abrir otra conexión.
        val open = nav.raiseTerminal(serverId, Target.Mterm(session))
        if (open != null) {
            pane?.let { open.command("pane.focus_id $it") }
            return
        }
        nav.openTerminal(server, Target.Mterm(session), pane)
    }

    override fun onDestroy() {
        if (current === this) current = null
        // Al recrearse por un cambio de configuración la nueva actividad reabre lo guardado.
        if (isFinishing || isChangingConfigurations) nav.closeAll()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVER = "server"
        const val EXTRA_SESSION = "session"
        const val EXTRA_PANE = "pane"
        const val EXTRA_TOKEN = "token"

        @Volatile private var token: String? = null

        /** Token aleatorio de esta instalación que llevan los intents de los avisos. */
        fun openToken(context: android.content.Context): String = token ?: synchronized(this) {
            token ?: run {
                val prefs = context.applicationContext.getSharedPreferences("open-token", MODE_PRIVATE)
                prefs.getString("token", null) ?: java.util.UUID.randomUUID().toString().also {
                    prefs.edit { putString("token", it) }
                }
            }.also { token = it }
        }

        private const val STATE_NAV = "nav"

        /** Para saber qué se está viendo desde el servicio de avisos. */
        @Volatile var current: MainActivity? = null
            private set

        fun visibleTerminal() = current?.nav?.visibleTerminal()
    }
}
