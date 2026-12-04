package es.mterm.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import es.mterm.android.MtermApp
import es.mterm.android.data.Settings
import es.mterm.android.service.AgentWatchService

@Composable
fun SettingsScreen(nav: Nav) {
    val app = MtermApp.instance
    val context = LocalContext.current
    val font by app.settings.fontSize.collectAsState()
    var interval by remember { mutableFloatStateOf(app.settings.watchInterval.toFloat()) }
    val watched = app.servers.servers.collectAsState().value.count { it.notify }

    Scaffold(topBar = { BackBar("Ajustes", nav) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp)) {
            Text("Tamaño de letra: ${"%.0f".format(font)} sp", style = MaterialTheme.typography.titleSmall)
            Text("También se cambia pellizcando la terminal.", color = MtermColors.muted)
            Slider(font, { app.settings.setFontSize(it) }, valueRange = Settings.MIN_FONT..Settings.MAX_FONT)
            Spacer(Modifier.height(24.dp))
            Text("Avisos de agentes", style = MaterialTheme.typography.titleSmall)
            Text(
                if (watched == 0) "Desactivados: actívalos en la ficha de cada servidor."
                else "Vigilando $watched ${if (watched == 1) "servidor" else "servidores"}.",
                color = MtermColors.muted,
            )
            Spacer(Modifier.height(8.dp))
            Text("Consultar cada ${interval.toInt()} s (si el mterm del servidor no sabe avisar solo)")
            Slider(interval, { interval = it }, valueRange = 10f..300f, onValueChangeFinished = {
                app.settings.watchInterval = interval.toInt()
                AgentWatchService.sync(context)
            })
        }
    }
}
