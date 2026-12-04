package es.mterm.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, nav: Nav, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        },
        actions = { actions() },
    )
}

fun copyToClipboard(context: Context, label: String, text: String, toast: String = "Copiado") {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
}

fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString()

/** El servidor es nuevo: enseñar la huella y preguntar. */
@Composable
fun HostKeyDialog(host: String, fingerprint: String, onAccept: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Servidor nuevo") },
        text = {
            Column {
                Text("Es la primera vez que te conectas a $host. Comprueba que su huella es esta antes de fiarte:")
                Spacer(Modifier.height(12.dp))
                Text(fingerprint, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(12.dp))
                Text("En el servidor: ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub", fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("Es correcta, conectar") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

@Composable
fun HostKeyChangedDialog(host: String, fingerprint: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¡La clave del servidor ha cambiado!") },
        text = {
            Text(
                "La clave de $host no es la que se guardó la primera vez (ahora: $fingerprint). " +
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
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column {
                help?.let { Text(it); Spacer(Modifier.height(8.dp)) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(label) },
                    singleLine = true,
                    visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    keyboardOptions = if (password) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onDone(text) }, enabled = text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}
