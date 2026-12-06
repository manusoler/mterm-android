package es.mterm.android.ui

import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import es.mterm.android.core.Native
import es.mterm.android.core.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import es.mterm.android.MtermApp
import es.mterm.android.data.ClipboardPolicy
import es.mterm.android.data.Settings
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import es.mterm.android.service.AgentWatchService

/** Muestra de cómo se ve la terminal con la letra elegida (la pinta la emulación VT real). */
@Composable
private fun TerminalPreview(fontSize: Float, modifier: Modifier) {
    val context = LocalContext.current
    val sample = remember {
        ("\u001b[1;32mmanu\u001b[0m:\u001b[1;34m~/app\u001b[0m$ git status\r\n" +
            " \u001b[31mM\u001b[0m src/main.rs\r\n\u001b[32mA\u001b[0m  docs/DESIGN.md\r\n" +
            "\u001b[7m inverso \u001b[0m \u001b[4msubrayado\u001b[0m \u001b[3mcursiva\u001b[0m \u001b[2mtenue\u001b[0m\r\n" +
            "┌─ mterm ─┐ ✓ ● ⚠ 界\r\n\u001b[38;5;208m256 colores\u001b[0m \u001b[38;2;255;105;180mtrue color\u001b[0m\r\n$ ").toByteArray()
    }
    val view = remember {
        lateinit var v: TerminalView
        v = TerminalView(context, object : TerminalView.Callbacks {
            override fun onGridSize(cols: Int, rows: Int) = v.setSnapshot(Snapshot(Native.preview(sample, cols, rows)))
            override fun onInput(data: ByteArray) {}
            override fun onScrollLines(lines: Int) {}
            override fun onFontSize(sp: Float) {}
            override fun onLongPress() {}
            override fun takeMods() = KeyEncoder.Mods()
        })
        v.isFocusable = false
        v.previewDescription = "Vista previa de la letra de la terminal"
        v
    }
    LaunchedEffect(fontSize) { view.setFontSize(fontSize) }
    AndroidView(factory = { view }, modifier = modifier)
}

@Composable
fun SettingsScreen(nav: Nav) {
    val app = MtermApp.instance
    val context = LocalContext.current
    val font by app.settings.fontSize.collectAsState()
    var interval by remember { mutableFloatStateOf(app.settings.watchInterval.toFloat()) }
    val watched = app.servers.servers.collectAsState().value.count { it.notify }

    Scaffold(topBar = { BackBar("Ajustes", nav) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).readableWidth().padding(ScreenMargin)) {
            SectionTitle("Tamaño de letra: ${"%.0f".format(font)} sp")
            SupportingText("También se cambia pellizcando la terminal.")
            Slider(
                font, { app.settings.setFontSize(it, persist = false) }, valueRange = Settings.MIN_FONT..Settings.MAX_FONT,
                onValueChangeFinished = { app.settings.setFontSize(app.settings.fontSize.value) },
                modifier = Modifier.semantics {
                    contentDescription = "Tamaño de letra de la terminal"
                    stateDescription = "${"%.0f".format(font)} sp"
                },
            )
            // Alto para sus 7 líneas a ese tamaño, más las que se parten con letra grande (y la del sistema).
            // El tamaño de la letra pasado a dp antes de multiplicar: la escala de letra de Android 14+
            // no es lineal y apenas agranda un valor grande.
            val previewH = with(LocalDensity.current) { font.sp.toDp() } * 1.3f * 10
            TerminalPreview(font, Modifier.fillMaxWidth().height(maxOf(170.dp, previewH)))
            Spacer(Modifier.height(24.dp))
            SectionTitle("Avisos de agentes")
            SupportingText(
                if (watched == 0) "Desactivados: actívalos en la ficha de cada servidor."
                else "Vigilando $watched ${if (watched == 1) "servidor" else "servidores"}.",
            )
            if (watched > 0) NotificationsOffWarning()
            Spacer(Modifier.height(8.dp))
            Text("Consultar cada ${interval.toInt()} s (si el mterm del servidor no sabe avisar solo)", style = MaterialTheme.typography.bodyMedium)
            Slider(interval, { interval = it }, valueRange = 10f..300f, modifier = Modifier.semantics {
                contentDescription = "Cada cuántos segundos consultar los agentes"
                stateDescription = "${interval.toInt()} segundos"
            }, onValueChangeFinished = {
                app.settings.watchInterval = interval.toInt()
                AgentWatchService.sync(context)
            })
            var lockDetail by remember { mutableStateOf(app.settings.lockScreenDetail) }
            SwitchRow(
                "Detalle en la pantalla de bloqueo",
                "Si no, con el móvil bloqueado solo se ve «Un agente te necesita» y el servidor.",
                lockDetail,
            ) { lockDetail = it; app.settings.lockScreenDetail = it }
            Spacer(Modifier.height(24.dp))
            SectionTitle("Bloqueo")
            var lock by remember { mutableStateOf(app.settings.appLock) }
            val canLock = remember { AppLock.available(context) }
            SwitchRow(
                "Pedir huella o el bloqueo del móvil",
                if (canLock) "Al abrir la app y al volver tras más de ${AppLock.GRACE_MS / 60_000} minutos fuera."
                else "Para usarlo, pon antes un bloqueo de pantalla en el móvil.",
                lock,
            ) { on ->
                // Activarlo pide desbloquear una vez: que se vea que funciona antes de depender de ello.
                if (!on) { lock = false; app.settings.appLock = false }
                else if (canLock) (context as? MainActivity)?.authenticate("Activar el bloqueo de mterm") { lock = true; app.settings.appLock = true }
            }
            Spacer(Modifier.height(24.dp))
            SectionTitle("Portapapeles desde el servidor")
            SupportingText("Cuando un programa del servidor (vim, tmux…) quiere copiar algo en el portapapeles del móvil.")
            var policy by remember { mutableStateOf(app.settings.clipboardPolicy) }
            Column(Modifier.selectableGroup()) {
                for ((p, label) in listOf(
                    ClipboardPolicy.ASK to "Preguntar cada vez",
                    ClipboardPolicy.ALWAYS to "Copiar sin preguntar",
                    ClipboardPolicy.NEVER to "No dejar nunca",
                )) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = policy == p, role = Role.RadioButton) { policy = p; app.settings.clipboardPolicy = p },
                    ) {
                        RadioButton(policy == p, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
            }
            var trusted by remember { mutableStateOf(app.settings.clipboardTrusted.size) }
            if (policy == ClipboardPolicy.ASK && trusted > 0) {
                TextButton(onClick = { app.settings.clipboardTrusted = emptySet(); trusted = 0 }) {
                    Text("Volver a preguntar en ${if (trusted == 1) "el servidor" else "los $trusted servidores"} con «siempre»")
                }
            }
        }
    }
}

/** Un ajuste de sí o no: toda la fila se pulsa, y TalkBack la lee como un interruptor. */
@Composable
fun SwitchRow(title: String, help: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            help?.let { SupportingText(it) }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked, onCheckedChange = null)
    }
}
