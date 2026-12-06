package es.mterm.android.ui

import android.os.Build
import androidx.compose.ui.window.DialogProperties
import android.annotation.SuppressLint
import android.view.MotionEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import es.mterm.android.service.AgentWatchService
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, nav: Nav, onBack: () -> Unit = { nav.pop() }, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        },
        actions = { actions() },
    )
}

/** Relleno de un TextButton suelto cuyo texto se alinea con el del resto de la pantalla. */
val FlushStart = PaddingValues(start = 0.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

/** Margen lateral de todas las pantallas. */
val ScreenMargin = 16.dp

/** Texto técnico (órdenes, huellas, detalles de un error): monoespaciado y un punto menor que el cuerpo. */
val CodeText = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)

/** Relleno y separación de las tarjetas de lista (servidores, sesiones, agentes): el mismo ritmo en todas. */
val CardPadding = 16.dp
val CardGap = 6.dp

/** Contenido de una pantalla: en horizontal y en tabletas no pasa de 600 dp y queda centrado. */
fun Modifier.readableWidth(): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 600.dp).fillMaxWidth()

/**
 * Copia [text]. Desde Android 13 el sistema ya enseña lo copiado: un «Copiado» propio se le
 * superponía, así que solo sale en versiones anteriores. Un [toast] propio, que dice algo más
 * (qué hacer con ello, o que lo copió un programa), sale siempre.
 */
/**
 * [sensitive]: lo que sale de una terminal (puede ser un token o una contraseña): el sistema no
 * lo enseña en su vista previa y los teclados con historial del portapapeles no lo guardan.
 */
fun copyToClipboard(context: Context, label: String, text: String, toast: String? = null, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive) markSensitive(clip)
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    val msg = toast ?: "Copiado".takeIf { Build.VERSION.SDK_INT < 33 }
    msg?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
}

/** Marca [clip] como sensible: Android 13+ no enseña su contenido en el aviso de «copiado». */
private fun markSensitive(clip: ClipData) {
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
}

/**
 * Lo que se copie dentro de [content] (p. ej. con el menú de un SelectionContainer) se marca
 * como sensible, igual que [copyToClipboard] con `sensitive = true`: el texto de una terminal
 * puede llevar contraseñas o tokens.
 */
@Composable
fun SensitiveClipboard(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val base = LocalClipboard.current
    val legacy = LocalClipboardManager.current
    val clipboard = remember(base) {
        object : Clipboard by base {
            override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                clipEntry?.clipData?.let(::markSensitive)
                base.setClipEntry(clipEntry)
            }
        }
    }
    val manager = remember(legacy, context) {
        object : androidx.compose.ui.platform.ClipboardManager by legacy {
            override fun setText(annotatedString: AnnotatedString) =
                copyToClipboard(context, "terminal", annotatedString.text, sensitive = true)
        }
    }
    CompositionLocalProvider(LocalClipboard provides clipboard, LocalClipboardManager provides manager, content = content)
}

fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString()

/** Vacía el portapapeles si lo que tiene cumple [pred] (p. ej. una clave privada ya importada). */
fun clearClipboardIf(context: Context, pred: (String) -> Boolean) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    val text = clipboardText(context) ?: return
    if (!pred(text)) return
    if (android.os.Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
}

/** El servidor es nuevo: enseñar la huella y preguntar. */
/**
 * Protege los botones que confirman algo delicado (aceptar una huella, generar o sustituir
 * la clave, instalarla) del tapjacking: si al pulsar había otra app encima de la ventana, el
 * toque no cuenta y se avisa. Android 12+ ya descarta esos toques; 8-11, no. Solo en esos
 * botones, no en toda la app: con un filtro de pantalla o una burbuja de chat la terminal
 * dejaría de responder.
 */
class TouchGuard(private val context: Context) {
    private var obscured = false

    @SuppressLint("InlinedApi") // PARTIALLY_OBSCURED es de Android 10; antes no llega nunca.
    @OptIn(ExperimentalComposeUiApi::class)
    val modifier: Modifier = Modifier.pointerInteropFilter { e ->
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            obscured = e.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
        }
        false
    }

    fun guard(action: () -> Unit): () -> Unit = {
        if (obscured) Toast.makeText(context, "Hay otra app encima de mterm: ciérrala para confirmar", Toast.LENGTH_LONG).show()
        else action()
    }
}

@Composable
fun rememberTouchGuard(): TouchGuard {
    val context = LocalContext.current
    return remember(context) { TouchGuard(context) }
}

/** La clave que presenta un servidor: su huella SHA256 y su tipo (`ed25519`, `ecdsa`, `rsa`…). */
data class HostKey(val fingerprint: String, val type: String?) {
    /** «ED25519 · SHA256:…», como la da `ssh-keygen -lf` (que pone el tipo al final). */
    val shown: String get() = listOfNotNull(type?.uppercase(), fingerprint).joinToString(" · ")

    companion object {
        /** El detalle del error del núcleo: «huella tipo» (la huella no lleva espacios). */
        fun parse(detail: String?): HostKey {
            val parts = detail.orEmpty().trim().split(' ', limit = 2)
            return HostKey(parts[0], parts.getOrNull(1)?.takeIf { it.isNotBlank() && it != "desconocido" })
        }
    }
}

@Composable
fun HostKeyDialog(host: String, key: HostKey, onAccept: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Servidor nuevo") },
        text = {
            Column {
                Text("Es la primera vez que te conectas a $host. Comprueba que su huella es esta antes de fiarte:")
                Spacer(Modifier.height(12.dp))
                // Destacada y copiable, para compararla con la del servidor.
                SelectionContainer {
                    Text(key.shown, fontFamily = FontFamily.Monospace, color = MtermColors.fg, style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(12.dp))
                Text("En el servidor:")
                // El fichero del tipo que ha presentado (no todos los servidores tienen ed25519).
                SelectionContainer {
                    Text("ssh-keygen -lf /etc/ssh/ssh_host_${key.type ?: "ed25519"}_key.pub", style = CodeText)
                }
            }
        },
        confirmButton = {
            val touch = rememberTouchGuard()
            TextButton(onClick = touch.guard(onAccept), modifier = touch.modifier) { Text("Es correcta, conectar") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

@Composable
fun HostKeyChangedDialog(host: String, key: HostKey, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¡La clave del servidor ha cambiado!") },
        text = {
            Text(
                "La clave de $host no es la que se guardó la primera vez (ahora: ${key.shown}). " +
                    "Puede que se haya reinstalado… o que alguien se esté haciendo pasar por él. " +
                    "Si estás seguro de que es lo primero, olvida la huella guardada en la ficha del servidor y vuelve a conectar."
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Entendido") } },
    )
}

/** Pide un texto (nombre de sesión, búsqueda, contraseña…). */
@Composable
fun TextPrompt(
    title: String,
    label: String,
    initial: String = "",
    password: Boolean = false,
    confirm: String = "Aceptar",
    help: String? = null,
    /** Una línea larga que se ve entera, partida en varias (la petición a un agente). */
    wrap: Boolean = false,
    /** Aviso bajo el campo según lo escrito (p. ej. «ya existe»), o `null`. */
    note: (String) -> String? = { null },
    /** El botón de aceptar según lo escrito; por defecto, [confirm]. */
    confirmFor: (String) -> String = { confirm },
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    // Con el cursor al final del texto inicial, para seguir escribiendo.
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    // El campo llega enfocado y con el teclado abierto, e Intro acepta: es lo único que hay que hacer.
    LaunchedEffect(Unit) { focus.requestFocus() }
    // Con poco alto (móvil en horizontal) el teclado deja sitio para una fila, no para un
    // diálogo con título: campo y botones en la misma fila, con el título como etiqueta.
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
    val field = @Composable { modifier: Modifier ->
        OutlinedTextField(
            value = text,
            // Partida solo a la vista: lo que se manda es una línea (un Intro de un teclado
            // físico no la corta).
            onValueChange = { text = if (wrap) it.copy(text = it.text.replace('\n', ' ')) else it },
            label = { Text(if (compact) title else label) },
            singleLine = !wrap || compact,
            maxLines = if (wrap && !compact) 5 else 1,
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            // Lo que se pide son nombres y órdenes (sesión, perfil y opciones del agente,
            // búsqueda): el teclado no debe corregirlos ni ponerles mayúscula.
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
                imeAction = if (password) ImeAction.Go else ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onAny = { if (text.text.isNotBlank()) onDone(text.text) }),
            supportingText = note(text.text)?.let { { Text(it) } },
            modifier = modifier.focusRequester(focus),
        )
    }
    val confirmButton = @Composable { TextButton(onClick = { onDone(text.text) }, enabled = text.text.isNotBlank()) { Text(confirmFor(text.text)) } }
    val cancelButton = @Composable { TextButton(onClick = onCancel) { Text("Cancelar") } }
    // El diálogo sabe dónde está el teclado (decorFitsSystemWindows = false + imePadding) y se
    // coloca encima de él.
    // Con algo escrito, un toque fuera sin querer no lo tira (Atrás y Cancelar, sí).
    val properties = DialogProperties(dismissOnClickOutside = text.text == initial, decorFitsSystemWindows = false)
    if (compact) {
        // Ancho propio: el de la plataforma deja el campo tan estrecho que la etiqueta se parte.
        Dialog(onDismissRequest = onCancel, properties = DialogProperties(dismissOnClickOutside = text.text == initial, decorFitsSystemWindows = false, usePlatformDefaultWidth = false)) {
            Surface(Modifier.imePadding().fillMaxWidth(0.85f).widthIn(max = 720.dp), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    field(Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    cancelButton()
                    confirmButton()
                }
            }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onCancel,
        properties = properties,
        modifier = Modifier.imePadding(),
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                help?.let { Text(it); Spacer(Modifier.height(8.dp)) }
                field(Modifier)
            }
        },
        confirmButton = confirmButton,
        dismissButton = cancelButton,
    )
}

/** ¿Puede la app enseñar notificaciones? (permiso en Android 13+ y canal no bloqueado). */
fun notificationsAllowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

/**
 * Aviso para cuando hay avisos de agentes activados pero Android no deja
 * notificar: sin él, el servicio vigilaría sin poder avisar nunca. Se
 * comprueba otra vez al volver de los ajustes del sistema.
 */
@Composable
fun NotificationsOffWarning() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(notificationsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        val now = notificationsAllowed(context)
        if (now != allowed) {
            allowed = now
            AgentWatchService.sync(context)
        }
        onPauseOrDispose { }
    }
    if (allowed) return
    Column(Modifier.padding(top = 8.dp)) {
        Text("Las notificaciones de mterm están desactivadas en Android: así no te llegará ningún aviso.", color = MtermColors.yellow)
        TextButton(onClick = {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(intent) }
        }) { Text("Activar las notificaciones") }
    }
}

/**
 * Algo que tarda unos segundos (instalar o importar la clave): se ve que está en
 * marcha y no se puede repetir mientras tanto.
 */
@Composable
fun BusyDialog(text: String) {
    AlertDialog(
        onDismissRequest = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(16.dp))
                Text(text)
            }
        },
        confirmButton = {},
    )
}

/** El resultado de una de esas operaciones, para leerlo con calma (un Toast se pierde). */
@Composable
fun ResultDialog(outcome: Outcome, onClose: () -> Unit) {
    // Éxito y fallo se distinguen de un vistazo: título, icono y color (no solo color).
    AlertDialog(
        onDismissRequest = onClose,
        icon = {
            if (outcome.ok) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MtermColors.green)
            else Icon(Icons.Filled.Error, contentDescription = null, tint = MtermColors.red)
        },
        title = { Text(outcome.title) },
        text = outcome.text?.let { { Text(it) } },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}

/** Cómo acabó una operación larga (instalar, importar), para [ResultDialog]. */
data class Outcome(val ok: Boolean, val title: String, val text: String? = null) {
    companion object {
        fun failed(title: String, reason: String) =
            Outcome(false, title, reason.replaceFirstChar { it.uppercase() }.let { if (it.endsWith('.') || it.endsWith(')')) it else "$it." })
    }
}
