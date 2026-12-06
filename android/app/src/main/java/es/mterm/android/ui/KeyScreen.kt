package es.mterm.android.ui

import androidx.compose.ui.window.DialogProperties
import android.content.Intent
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.mterm.android.MtermApp
import es.mterm.android.core.MtermException
import es.mterm.android.core.Native
import es.mterm.android.data.Server
import es.mterm.android.session.connectFailure
import es.mterm.android.session.nestedSshFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** La clave del móvil y las formas de darla de alta en un servidor (ADR 0004). */
@Composable
fun KeyScreen(nav: Nav) {
    val app = MtermApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var restricted by remember { mutableStateOf(app.settings.restrictedKey) }
    var version by remember { mutableIntStateOf(0) }
    var line by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Outcome?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(restricted, version) {
        line = withContext(Dispatchers.IO) { runCatching { app.deviceKey.publicLine(restricted) }.getOrElse { "error: ${it.message}" } }
    }

    Scaffold(topBar = { BackBar("Clave del móvil", nav) }) { pad ->
        Column(Modifier.padding(pad).readableWidth().padding(ScreenMargin).verticalScroll(rememberScrollState())) {
            Text("Para entrar en un servidor con esta clave, su línea tiene que estar en ~/.ssh/authorized_keys del usuario.")
            Spacer(Modifier.height(12.dp))
            Card(Modifier.fillMaxWidth(), colors = mtermCardColors()) {
                SelectionContainer {
                    Text(line ?: "…", style = CodeText, modifier = Modifier.padding(12.dp))
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth()
                    .toggleable(value = restricted, role = Role.Switch) { restricted = it; app.settings.restrictedKey = it },
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Con restricciones")
                    // Lo que hace de verdad: «restrict,pty» quita túneles y reenvíos, pero el
                    // shell sigue siendo completo. Prometer más daría una confianza que no toca.
                    SupportingText(
                        "Sin reenvío de puertos ni de agente: dificulta usar la clave como túnel, pero da shell completo. " +
                            "Si pierdes el móvil, quita su línea de ~/.ssh/authorized_keys en cada servidor.",
                    )
                }
                Spacer(Modifier.width(16.dp))
                Switch(restricted, onCheckedChange = null)
            }
            Spacer(Modifier.height(16.dp))
            val l = line ?: ""
            // Mientras se calcula o si no se pudo leer la clave, no hay nada que copiar ni instalar.
            val ok = line != null && !l.startsWith("error:")
            // Texto centrado también cuando, con letra grande, un botón pasa a dos líneas.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { copyToClipboard(context, "clave", l) }, enabled = ok, modifier = Modifier.fillMaxWidth()) { Text("Copiar la línea", textAlign = TextAlign.Center) }
                OutlinedButton(enabled = ok, onClick = { copyToClipboard(context, "comando", Native.installCommand(l), "Comando copiado: pégalo en un shell del servidor") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Copiar el comando que la instala", textAlign = TextAlign.Center)
                }
                OutlinedButton(enabled = ok, onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Clave SSH de mterm-android")
                        .putExtra(Intent.EXTRA_TEXT, "$l\n\nPara instalarla en el servidor:\n${Native.installCommand(l)}\n")
                    context.startActivity(Intent.createChooser(send, "Enviar la clave"))
                }, modifier = Modifier.fillMaxWidth()) { Text("Compartir (correo, KDE Connect…)", textAlign = TextAlign.Center) }
                OutlinedButton(onClick = { dialog = "via" }, enabled = ok, modifier = Modifier.fillMaxWidth()) { Text("Instalarla a través de otro servidor…", textAlign = TextAlign.Center) }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            SectionTitle("Otras opciones")
            // Sin el margen propio del botón: el texto, alineado con el resto de la pantalla.
            TextButton(onClick = { dialog = "import" }, contentPadding = FlushStart) { Text("Importar una clave privada…") }
            TextButton(onClick = { dialog = "regen" }, contentPadding = FlushStart) { Text("Generar una clave nueva…", color = MtermColors.red) }
        }
    }

    when (dialog) {
        "regen" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("¿Generar una clave nueva?") },
            text = { Text("La actual deja de existir: no podrás entrar en los servidores que la tengan hasta instalar la nueva.") },
            confirmButton = {
                val touch = rememberTouchGuard()
                TextButton(modifier = touch.modifier, onClick = touch.guard {
                    dialog = null
                    scope.launch {
                        withContext(Dispatchers.IO) { app.deviceKey.regenerate() }
                        app.connections.dropAll()
                        version++
                    }
                }) { Text("Generar", color = MtermColors.red) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancelar") } },
        )
        "import" -> ImportDialog(importError, onEdit = { importError = null }, onDone = { pem, pass ->
            busy = "Importando la clave…"
            scope.launch {
                val ok = withContext(Dispatchers.IO) { runCatching { app.deviceKey.import(pem, pass) }.isSuccess }
                busy = null
                if (ok) {
                    // Solo si de verdad cambió la clave: las conexiones con la anterior sobran.
                    clearClipboardIf(context) { it.contains("PRIVATE KEY") }
                    app.connections.dropAll()
                    version++
                    dialog = null
                    result = Outcome(true, "Clave importada", "Instala su línea en los servidores para poder entrar con ella.")
                } else {
                    // El diálogo sigue abierto con lo escrito: basta corregir la frase.
                    importError = "No es una clave privada OpenSSH válida, o la frase no es la suya."
                }
            }
        }, onCancel = {
            dialog = null
            importError = null
            // Lo pegado no se ha importado, pero una clave privada no se queda en el portapapeles.
            clearClipboardIf(context) { it.contains("PRIVATE KEY") }
        })
        "via" -> ViaServerDialog(app.servers.servers.collectAsState().value, onDone = { via, target ->
            dialog = null
            busy = "Instalando la clave en ${target.label} a través de ${via.label}…"
            scope.launch {
                val msg = run {
                    val l = line?.takeUnless { it.startsWith("error:") }
                        ?: return@run Outcome.failed("No se pudo instalar", "no se puede leer la clave del móvil")
                    val remote = try {
                        app.connections.get(via)
                    } catch (e: MtermException) {
                        return@run Outcome.failed("No se pudo instalar", connectFailure(e.kind, e.message, via.label))
                    }
                    val cmd = Native.installCommand(l)
                    // Destino entre comillas y tras «--»: un espacio o un «-» al principio
                    // no puede convertirse en otro comando ni en una opción de ssh.
                    val sshTarget = "-p ${target.port} -- ${shellQuote("${target.user}@${target.host}")}"
                    try {
                        withContext(Dispatchers.IO) {
                            remote.exec("ssh -o BatchMode=yes -o ConnectTimeout=10 $sshTarget ${shellQuote(cmd)}")
                        }
                        Outcome(true, "Clave instalada", "En ${target.label}, a través de ${via.label}.")
                    } catch (e: MtermException) {
                        Outcome.failed("No se pudo instalar", nestedSshFailure(e.message, via.label, target.label))
                    }
                }
                busy = null
                result = msg
            }
        }, onCancel = { dialog = null })
    }
    busy?.let { BusyDialog(it) }
    result?.let { ResultDialog(it) { result = null } }
}

/** Comillas simples de shell. */
fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

@Composable
private fun ImportDialog(error: String?, onEdit: () -> Unit, onDone: (String, String?) -> Unit, onCancel: () -> Unit) {
    var pem by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        // Con una clave pegada, un toque fuera sin querer no la tira.
        properties = DialogProperties(dismissOnClickOutside = pem.isEmpty() && pass.isEmpty()),
        title = { Text("Importar clave privada") },
        text = {
            // Desplazable: con letra grande no cabe y los campos quedaban aplastados.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SupportingText("Pega una clave en formato OpenSSH. Mejor una propia del móvil que la del PC: así puedes quitarle el acceso solo a él.")
                Text(
                    "Sustituye a la clave actual del móvil, que deja de existir: no podrás entrar en los servidores que solo tengan esa.",
                    color = MtermColors.red, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                OutlinedTextField(
                    pem, { pem = it; onEdit() }, label = { Text("Clave privada (formato OpenSSH)") },
                    placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----", style = CodeText) },
                    minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth(),
                    // Sin autocorrección ni sugerencias: que el teclado no corrija la clave ni
                    // aprenda trozos de ella.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    pass, { pass = it; onEdit() }, label = { Text("Frase (si tiene)") }, singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            val touch = rememberTouchGuard()
            TextButton(enabled = pem.contains("PRIVATE KEY"), modifier = touch.modifier, onClick = touch.guard { onDone(pem.trim() + "\n", pass.ifBlank { null }) }) {
                Text("Sustituir", color = if (pem.contains("PRIVATE KEY")) MtermColors.red else Color.Unspecified)
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

/** Opción de radio: toda la fila es el objetivo (un solo elemento para TalkBack). */
@Composable
private fun RadioRow(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(label, color = if (enabled) Color.Unspecified else MtermColors.muted)
    }
}

@Composable
private fun ViaServerDialog(servers: List<Server>, onDone: (Server, Server) -> Unit, onCancel: () -> Unit) {
    var via by remember { mutableStateOf<Server?>(null) }
    var target by remember { mutableStateOf<Server?>(null) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Instalar a través de otro servidor") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SupportingText("Desde un servidor en el que el móvil ya entra (A) se ejecuta ssh hacia el otro (B) para añadir la clave. A tiene que poder entrar en B con su propia clave.")
                Spacer(Modifier.height(8.dp))
                if (servers.size < 2) {
                    // Con uno solo no hay B que elegir: decirlo en vez de dejar la lista vacía.
                    Text("Hacen falta al menos dos servidores en la app: añade también el servidor B (el que aún no tiene la clave) y vuelve aquí.")
                    return@Column
                }
                Text("A (ya entra el móvil):", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    servers.forEach { s ->
                        RadioRow(s.label, via == s) {
                            via = s
                            // B no puede ser A: se vacía. Con dos servidores, B es el otro.
                            if (target == s) target = null
                            if (target == null && servers.size == 2) target = servers.first { it != s }
                        }
                    }
                }
                Text("B (instalar aquí):", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    // El de A sigue en la lista, desactivado: si desapareciera, las filas de abajo
                    // cambiarían de sitio justo bajo el dedo.
                    servers.forEach { s ->
                        RadioRow(if (s == via) "${s.label} (es A)" else s.label, target == s, enabled = s != via) { target = s }
                    }
                }
            }
        },
        confirmButton = {
            val touch = rememberTouchGuard()
            TextButton(enabled = via != null && target != null && via != target, modifier = touch.modifier, onClick = touch.guard { onDone(via!!, target!!) }) { Text("Instalar") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}
