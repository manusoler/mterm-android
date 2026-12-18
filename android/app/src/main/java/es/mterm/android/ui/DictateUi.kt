package es.mterm.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat

/**
 * «Dictar»: un cuadro de texto normal donde se dicta (con el reconocimiento de voz del móvil,
 * sin salir de la app, o con el micrófono del teclado) y se repasa lo dictado antes de mandarlo
 * a la terminal. En la terminal el teclado va como contraseña visible y sin aprender (ver
 * TerminalView), y así Gboard no ofrece su micrófono; aquí sí.
 *
 * @param onSend lo escrito y si va seguido de un Intro.
 */
@Composable
internal fun DictateDialog(onSend: (text: String, enter: Boolean) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(TextFieldValue("")) }
    var listening by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val available = remember { SpeechRecognizer.isRecognitionAvailable(context) }
    // Lo que había antes de empezar a escuchar: lo reconocido se pone detrás y se va
    // rehaciendo con cada resultado parcial.
    var base by remember { mutableStateOf("") }

    fun show(s: String) {
        text = TextFieldValue(s, TextRange(s.length))
    }

    val recognizer = remember { if (available) SpeechRecognizer.createSpeechRecognizer(context) else null }
    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { note = null }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { show(base + it) }
            }

            override fun onResults(results: Bundle?) {
                listening = false
                best(results)?.let { show(base + it) }
            }

            override fun onError(error: Int) {
                listening = false
                note = when (error) {
                    // Silencio o nada entendido: no es un fallo, se vuelve a tocar el micro.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No se ha entendido nada. Toca el micrófono para volver a intentarlo."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Sin permiso para el micrófono."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "El reconocimiento de voz no tiene red."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "El reconocimiento de voz está ocupado; prueba otra vez."
                    else -> "El reconocimiento de voz ha fallado (error $error)."
                }
            }
        })
        onDispose { recognizer?.destroy() }
    }

    fun start() {
        val r = recognizer ?: return
        val current = text.text
        base = if (current.isEmpty() || current.last().isWhitespace()) current else "$current "
        note = null
        listening = true
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    fun stop() {
        recognizer?.stopListening()
        listening = false
    }

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else note = "Sin permiso para el micrófono: puedes dictar con el micrófono del teclado."
    }

    fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun listen() = if (micGranted()) start() else askMic.launch(Manifest.permission.RECORD_AUDIO)

    // Se viene a dictar: se empieza a escuchar al abrir.
    LaunchedEffect(Unit) { if (available) listen() }

    val send = { enter: Boolean ->
        stop()
        onSend(text.text.trim(), enter)
    }
    val empty = text.text.isBlank()
    AlertDialog(
        onDismissRequest = { stop(); onCancel() },
        // Con algo dictado, un toque fuera sin querer no lo tira (Atrás y Cancelar, sí).
        properties = DialogProperties(dismissOnClickOutside = empty, decorFitsSystemWindows = false),
        modifier = Modifier.imePadding(),
        title = { Text("Dictar") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    // Escribir a mano mientras escucha: manda lo escrito, se deja de escuchar.
                    onValueChange = { if (listening) stop(); text = it },
                    label = { Text("Se escribirá en la terminal") },
                    maxLines = 6,
                    // Un campo de texto normal: con sugerencias y con el micrófono del teclado.
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (recognizer != null) {
                        IconButton(onClick = { if (listening) stop() else listen() }) {
                            Icon(
                                if (listening) Icons.Default.Stop else Icons.Default.Mic,
                                if (listening) "Dejar de escuchar" else "Dictar",
                                tint = if (listening) MtermColors.red else MtermColors.accent,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        note ?: when {
                            recognizer == null -> "Este móvil no tiene reconocimiento de voz: usa el micrófono del teclado."
                            listening -> "Escuchando…"
                            else -> "Toca el micrófono para dictar más."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MtermColors.muted,
                    )
                }
            }
        },
        confirmButton = {
            Row {
                // Sin Intro: para seguir escribiendo en la terminal antes de mandarlo.
                TextButton(onClick = { send(false) }, enabled = !empty) { Text("Escribir") }
                TextButton(onClick = { send(true) }, enabled = !empty) { Text("Enviar") }
            }
        },
        dismissButton = { TextButton(onClick = { stop(); onCancel() }) { Text("Cancelar") } },
    )
}

private fun best(results: Bundle?): String? =
    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotEmpty() }
