package es.mterm.android.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import es.mterm.android.MtermApp
import es.mterm.android.session.Target

class MainActivity : ComponentActivity() {
    private val nav = Nav()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        current = this
        setContent {
            MtermTheme {
                Surface(Modifier.fillMaxSize()) {
                    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
                    Box(Modifier.fillMaxSize()) {
                        when (val s = nav.top) {
                            Screen.Servers -> ServersScreen(nav)
                            is Screen.EditServer -> EditServerScreen(nav, s.id)
                            is Screen.ServerHome -> ServerHomeScreen(nav, s.id)
                            is Screen.Terminal -> TerminalScreen(nav, s.session)
                            Screen.Key -> KeyScreen(nav)
                            Screen.Settings -> SettingsScreen(nav)
                        }
                    }
                }
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Notificación de un agente: abrir su sesión con su pane enfocado. */
    private fun handleIntent(intent: Intent?) {
        val serverId = intent?.getStringExtra(EXTRA_SERVER) ?: return
        val session = intent.getStringExtra(EXTRA_SESSION) ?: return
        val pane = intent.getIntExtra(EXTRA_PANE, 0).takeIf { it > 0 }
        intent.removeExtra(EXTRA_SERVER)
        val server = MtermApp.instance.servers.get(serverId) ?: return
        val visible = nav.visibleTerminal()
        if (visible != null && visible.server.id == serverId && visible.target == Target.Mterm(session)) {
            pane?.let { visible.command("pane.focus_id $it") }
            return
        }
        nav.openTerminal(server, Target.Mterm(session), pane)
    }

    override fun onDestroy() {
        if (current === this) current = null
        if (isFinishing) nav.closeAll()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVER = "server"
        const val EXTRA_SESSION = "session"
        const val EXTRA_PANE = "pane"

        /** Para saber qué se está viendo desde el servicio de avisos. */
        @Volatile var current: MainActivity? = null
            private set

        fun visibleTerminal() = current?.nav?.visibleTerminal()
    }
}
