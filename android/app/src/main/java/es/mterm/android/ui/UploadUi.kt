package es.mterm.android.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import es.mterm.android.service.UploadService
import es.mterm.android.session.TerminalSession
import es.mterm.android.session.TerminalSession.UploadRequest
import es.mterm.android.session.TerminalSession.UploadState
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * «Subir fichero…»: se elige un fichero del móvil con el selector del sistema (sin permisos de
 * almacenamiento), se confirma la carpeta del servidor (la del pane, si se sabe) y se sube por
 * SSH. Pinta sus diálogos y devuelve la función que lo arranca.
 *
 * @param paste escribe un texto en la terminal (la ruta del fichero ya subido).
 */
@Composable
internal fun rememberUpload(session: TerminalSession, paste: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by session.upload.collectAsState()
    // Carpeta del pane al pedir la subida: se pregunta antes de abrir el selector, que deja la
    // app en segundo plano. Vacía: no se sabe. Guardada: Android puede recrear la actividad.
    var paneDir by rememberSaveable { mutableStateOf("") }
    var ask by remember { mutableStateOf<UploadRequest?>(null) }
    // Del selector al comienzo de la subida, la app tiene que seguir contando como a la vista
    // (ver UploadService): el selector es otra app, y Android 15 cortaría la conexión (y con
    // ella un shell SSH) mientras se elige el fichero.
    val keepAlive = remember { booleanArrayOf(false) }
    fun keep(on: Boolean) {
        if (keepAlive[0] == on) return
        keepAlive[0] = on
        if (on) UploadService.acquire(context.applicationContext) else UploadService.release()
    }
    DisposableEffect(Unit) { onDispose { keep(false) } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val (name, size) = describe(context, uri)
            ask = UploadRequest(uri, name, paneDir, size)
        } else {
            keep(false)
        }
    }

    ask?.let { req ->
        DestinationDialog(
            req,
            onUpload = { dir, name ->
                ask = null
                // La subida mantiene el servicio por su cuenta: se suelta después de que lo tome.
                session.startUpload(context.applicationContext.contentResolver, req.copy(dir = dir, name = name))
                keep(false)
            },
            onCancel = { ask = null; keep(false) },
        )
    }

    when (val st = state) {
        null -> {}
        is UploadState.Running -> AlertDialog(
            // Ni un toque fuera ni Atrás la cancelan sin querer: solo el botón.
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Subiendo…") },
            text = {
                Column {
                    Text(st.name)
                    Spacer(Modifier.height(12.dp))
                    val total = st.total?.takeIf { it > 0 }
                    if (total != null) {
                        LinearProgressIndicator(progress = { (st.sent.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(if (total != null) "${formatSize(st.sent)} de ${formatSize(total)}" else formatSize(st.sent), color = MtermColors.muted)
                }
            },
            confirmButton = { TextButton(onClick = { session.dismissUpload() }) { Text("Cancelar") } },
        )
        is UploadState.Exists -> AlertDialog(
            onDismissRequest = { session.dismissUpload() },
            title = { Text("¿Sustituir el fichero?") },
            text = { Text("«${st.request.name}» ya existe en ${st.request.dir.ifBlank { "~" }}. Si sigues, se pierde el que hay.") },
            confirmButton = {
                TextButton(onClick = { session.dismissUpload(); session.startUpload(context.applicationContext.contentResolver, st.request, overwrite = true) }) {
                    Text("Sustituir", color = MtermColors.red)
                }
            },
            dismissButton = { TextButton(onClick = { session.dismissUpload() }) { Text("Cancelar") } },
        )
        is UploadState.Done -> AlertDialog(
            onDismissRequest = { session.dismissUpload() },
            title = { Text("Fichero subido") },
            text = { SelectionContainer { Text(st.path, fontFamily = FontFamily.Monospace) } },
            confirmButton = { TextButton(onClick = { session.dismissUpload(); paste(shellPath(st.path)) }) { Text("Pegar la ruta") } },
            dismissButton = { TextButton(onClick = { session.dismissUpload() }) { Text("Cerrar") } },
        )
        is UploadState.Failed -> AlertDialog(
            onDismissRequest = { session.dismissUpload() },
            title = { Text("No se pudo subir") },
            text = { Text(st.message.replaceFirstChar { it.uppercase() }) },
            confirmButton = { TextButton(onClick = { session.dismissUpload() }) { Text("Cerrar") } },
        )
    }

    return {
        if (state is UploadState.Running) {
            Toast.makeText(context, "Ya hay una subida en marcha", Toast.LENGTH_SHORT).show()
        } else {
            keep(true)
            scope.launch {
                paneDir = session.cwd().orEmpty()
                runCatching { picker.launch(arrayOf("*/*")) }.onFailure {
                    keep(false)
                    Toast.makeText(context, "No hay ninguna app para elegir ficheros", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

/** Carpeta y nombre con los que se sube, editables. */
@Composable
private fun DestinationDialog(req: UploadRequest, onUpload: (dir: String, name: String) -> Unit, onCancel: () -> Unit) {
    val known = req.dir.isNotBlank()
    // Con el cursor al final: de una ruta larga lo que importa ver es dónde acaba.
    var dir by remember { mutableStateOf(req.dir.ifBlank { "~" }.let { TextFieldValue(it, TextRange(it.length)) }) }
    var name by remember { mutableStateOf(req.name) }
    // Rutas y nombres: el teclado no debe corregirlos ni ponerles mayúscula.
    val keyboard = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done)
    val nameOk = name.isNotBlank() && '/' !in name && name != "." && name != ".."
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false, decorFitsSystemWindows = false),
        modifier = Modifier.imePadding(),
        title = { Text("Subir fichero") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = dir, onValueChange = { dir = it.copy(text = it.text.replace("\n", "")) }, singleLine = true, keyboardOptions = keyboard,
                    label = { Text("Carpeta en el servidor") },
                    supportingText = { Text(if (known) "Donde está la terminal ahora" else "No se sabe dónde está la terminal: «~» es tu carpeta personal") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name, onValueChange = { name = it.replace("\n", "") }, singleLine = true, keyboardOptions = keyboard,
                    label = { Text("Nombre") },
                    isError = !nameOk,
                    supportingText = { Text(if (!nameOk) "Un nombre sin «/»" else req.size?.let { formatSize(it) }.orEmpty()) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onUpload(dir.text.trim(), name.trim()) }, enabled = nameOk && dir.text.isNotBlank()) { Text("Subir") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

/** Nombre y tamaño que el proveedor del fichero dice que tiene (el tamaño puede no saberse). */
private fun describe(context: Context, uri: Uri): Pair<String, Long?> {
    var name: String? = null
    var size: Long? = null
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                size = if (c.isNull(1)) null else c.getLong(1).takeIf { it >= 0 }
            }
        }
    }
    val clean = name?.substringAfterLast('/')?.filterNot { it.isISOControl() }?.trim().orEmpty()
    return (clean.ifEmpty { uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "fichero" }) to size
}

internal fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale("es"), "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale("es"), "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale("es"), "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

/** La ruta lista para pegar en un shell: entre comillas simples si lleva algo que el shell interpretaría. */
internal fun shellPath(path: String): String =
    if (path.isNotEmpty() && path.all { it.isLetterOrDigit() || it in "/._-+@%,:=" }) path else "'" + path.replace("'", "'\\''") + "'"
