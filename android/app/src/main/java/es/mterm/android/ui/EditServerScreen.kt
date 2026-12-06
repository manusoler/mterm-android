package es.mterm.android.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import es.mterm.android.data.parseAddress
import es.mterm.android.MtermApp
import es.mterm.android.data.Server
import es.mterm.android.service.AgentWatchService

@Composable
fun EditServerScreen(nav: Nav, id: String?) {
    val app = MtermApp.instance
    val context = LocalContext.current
    // Recordado: al borrar, la pantalla sigue a la vista durante la transición de salida.
    val existing = remember(id) { id?.let { app.servers.get(it) } }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: 22).toString()) }
    var user by remember { mutableStateOf(existing?.user ?: "") }
    var notify by remember { mutableStateOf(existing?.notify ?: false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    // Hasta que Android conteste al permiso no se sabe si hay que avisar de que falta.
    var permissionAsked by remember { mutableStateOf(existing?.notify == true || Build.VERSION.SDK_INT < 33) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionAsked = true }

    // Lo que quedará al repartir «usuario@host:puerto» (al salir del campo o al guardar):
    // con eso se valida, para no decir «falta el usuario» si va delante del host.
    val parsed = parseAddress(host)
    val effUser = parsed.user ?: user
    val effPort = parsed.port?.filter(Char::isDigit)?.ifEmpty { null } ?: port
    val portBad = effPort.toIntOrNull() !in 1..65535
    /** «usuario@host:puerto» escrito o pegado en el campo del host: cada parte a su campo. */
    fun splitHost(text: String) {
        val a = parseAddress(text)
        host = a.host
        a.user?.let { user = it }
        a.port?.filter(Char::isDigit)?.ifEmpty { null }?.let { port = it }
    }
    val hostBad = parsed.host.any { it.isWhitespace() || it == '/' }
    val valid = parsed.host.isNotBlank() && !hostBad && effUser.isNotBlank() && !portBad
    // Por qué «Guardar» está desactivado.
    // Atrás con cambios sin guardar pregunta antes de perderlos.
    val dirty = name != (existing?.name ?: "") || host != (existing?.host ?: "") || user != (existing?.user ?: "") ||
        port != (existing?.port ?: 22).toString() || notify != (existing?.notify ?: false)
    var confirmDiscard by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty) { confirmDiscard = true }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("¿Descartar los cambios?") },
            text = { Text("Lo que has escrito en este servidor no se ha guardado.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; nav.pop() }) { Text("Descartar", color = MtermColors.red) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Seguir editando") } },
        )
    }
    // Al crear, el cursor en lo primero obligatorio (el nombre es opcional) y el teclado abierto.
    val hostFocus = remember { FocusRequester() }
    if (existing == null) LaunchedEffect(Unit) { hostFocus.requestFocus() }
    val missing = listOfNotNull("el host".takeIf { parsed.host.isBlank() }, "un host válido".takeIf { hostBad }, "el usuario".takeIf { effUser.isBlank() }, "un puerto válido".takeIf { portBad })

    Scaffold(topBar = { BackBar(if (existing == null) "Nuevo servidor" else "Editar servidor", nav, onBack = { if (dirty) confirmDiscard = true else nav.pop() }) }) { pad ->
        Column(
            // imePadding antes del desplazamiento: dentro, el margen del teclado se desplazaba con
            // el contenido y el campo con foco quedaba tapado.
            Modifier.padding(pad).consumeWindowInsets(pad).imePadding().readableWidth().verticalScroll(rememberScrollState()).padding(ScreenMargin),
        ) {
            OutlinedTextField(name, { name = it }, label = { Text("Nombre (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
            // Aire entre campos: pegados, la etiqueta flotante del siguiente tocaba el borde.
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                host,
                // Pegado de una vez, se reparte al momento; tecleado, al salir del campo
                // (letra a letra, «host:» aún no lleva el puerto).
                { if (it.length - host.length > 1) splitHost(it) else host = it.trim() },
                label = { Text("Host o IP") }, singleLine = true,
                placeholder = { Text("también usuario@host:puerto") },
                modifier = Modifier.fillMaxWidth().focusRequester(hostFocus).onFocusChanged { if (!it.isFocused) splitHost(host) },
                isError = hostBad,
                supportingText = if (hostBad) ({ Text("Solo el nombre o la IP, sin espacios ni rutas") }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(8.dp))
            Row {
                OutlinedTextField(
                    user, { user = it.trim() }, label = { Text("Usuario") }, singleLine = true, modifier = Modifier.weight(2f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Next),
                )
                Spacer(Modifier.padding(4.dp))
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit) }, label = { Text("Puerto") }, singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    isError = port.toIntOrNull() !in 1..65535,
                    supportingText = if (port.toIntOrNull() !in 1..65535) ({ Text("1 a 65535") }) else null,
                )
            }
            Spacer(Modifier.height(16.dp))
            // La fila entera es el interruptor: más fácil de tocar y TalkBack lo lee con su texto.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().toggleable(value = notify, role = Role.Switch) {
                    notify = it
                    if (it && Build.VERSION.SDK_INT >= 33) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Avisar de los agentes")
                    SupportingText("Notificación cuando un agente de este servidor te necesite (requiere mterm en el servidor).")
                }
                Spacer(Modifier.width(16.dp))
                Switch(notify, onCheckedChange = null)
            }
            if (notify && permissionAsked) NotificationsOffWarning()
            Spacer(Modifier.height(24.dp))
            Button(
                enabled = valid,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    splitHost(host)
                    val saved = Server(existing?.id ?: "", name.trim(), host, port.toInt(), user, notify)
                    // Otro destino: la conexión abierta apunta al de antes.
                    if (existing != null && (existing.host != saved.host || existing.port != saved.port || existing.user != saved.user)) {
                        app.connections.drop(existing.id)
                    }
                    app.servers.upsert(saved)
                    AgentWatchService.sync(context)
                    nav.pop()
                },
            ) { Text("Guardar") }
            if (missing.isNotEmpty()) {
                SupportingText("Para guardar " + (if (missing.size > 1) "faltan " else "falta ") + (missing.dropLast(1).joinToString(", ").ifEmpty { null }?.let { "$it y " } ?: "") + missing.last() + ".")
            }
            if (existing != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { confirmForget = true }) { Text("Olvidar la huella guardada del servidor", textAlign = TextAlign.Center) }
                Spacer(Modifier.height(8.dp))
                TextButton(modifier = Modifier.fillMaxWidth(), onClick = { confirmDelete = true }) { Text("Borrar servidor", color = MtermColors.red) }
            }
        }
    }
    // Olvidar la huella corta la conexión (y con ella los avisos) hasta volver a aceptarla:
    // no al primer toque, justo debajo de «Guardar».
    if (confirmForget && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("¿Olvidar la huella?") },
            text = { Text("Al conectar se volverá a preguntar si la clave de ${existing.host} es correcta. Hasta aceptarla, no llegan avisos de sus agentes.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmForget = false
                    app.connections.drop(existing.id)
                    val forgot = app.knownHosts.forget(existing.host, existing.port)
                    Toast.makeText(context, if (forgot) "Huella olvidada: se preguntará al conectar" else "No había huella guardada", Toast.LENGTH_SHORT).show()
                }) { Text("Olvidar", color = MtermColors.red) }
            },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancelar") } },
        )
    }
    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Borrar ${existing.label}?") },
            text = { Text("Solo se borra de la app; las sesiones del servidor no se tocan.") },
            confirmButton = {
                TextButton(onClick = {
                    app.connections.drop(existing.id)
                    app.servers.delete(existing.id)
                    AgentWatchService.sync(context)
                    nav.pop()
                }) { Text("Borrar", color = MtermColors.red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }
}
