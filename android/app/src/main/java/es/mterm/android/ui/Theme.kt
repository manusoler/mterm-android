package es.mterm.android.ui

import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.Modifier
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color

/** Colores del tema oscuro de mterm-gui, para que la app se sienta de la familia. */
object MtermColors {
    val bg = Color(0xff1e1e2e)
    val surface = Color(0xff262637)
    val fg = Color(0xffd8d8d8)
    val accent = Color(0xff61afef)
    val green = Color(0xff98c379)
    val yellow = Color(0xffe5c07b)
    val red = Color(0xffe06c75)
    val muted = Color(0xff8a8fa0)
    /** Separadores y bordes secundarios. */
    val outlineVariant = Color(0xff45475a)
    /** Pista vacía de los deslizadores: 3,3:1 sobre el fondo. */
    val track = Color(0xff6c7086)
}

@Composable
fun MtermTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = MtermColors.accent,
            onPrimary = MtermColors.bg,
            primaryContainer = MtermColors.accent,
            onPrimaryContainer = MtermColors.bg,
            secondary = MtermColors.green,
            background = MtermColors.bg,
            onBackground = MtermColors.fg,
            surface = MtermColors.bg,
            onSurface = MtermColors.fg,
            surfaceVariant = MtermColors.surface,
            onSurfaceVariant = MtermColors.muted,
            surfaceContainer = MtermColors.surface,
            surfaceContainerHigh = MtermColors.surface,
            // Tarjetas: la superficie de mterm, no el gris de serie de Material
            // (con él, el texto apagado no llegaba al contraste mínimo).
            surfaceContainerHighest = MtermColors.surface,
            surfaceContainerLow = MtermColors.surface,
            surfaceContainerLowest = MtermColors.bg,
            error = MtermColors.red,
            // Sin estos, Material pone sus violetas de serie: bordes de campos y botones
            // (#938f99) y la pista vacía de los deslizadores (#4a4458, 1,8:1 sobre el fondo).
            outline = MtermColors.muted,
            outlineVariant = MtermColors.outlineVariant,
            secondaryContainer = MtermColors.track,
            onSecondaryContainer = MtermColors.fg,
        ),
        content = content,
    )
}

/** Color del estado de un agente (`agents_json`: working, needs-input, idle, error…). */
fun agentColor(state: String?): Color = when (state) {
    "needs-input", "NeedsInput" -> MtermColors.yellow
    "error" -> MtermColors.red
    "working", "Working", "starting", "Starting" -> MtermColors.accent
    "idle", "Idle" -> MtermColors.green
    else -> MtermColors.muted
}

/** El estado de agente de una pestaña en palabras, para TalkBack. */
fun agentWords(state: String?): String? = when (state) {
    "NeedsInput" -> "agente que te necesita"
    "Working" -> "agente trabajando"
    "Starting" -> "agente arrancando"
    "Idle" -> "agente en espera"
    "Exited" -> "agente terminado"
    else -> null
}

/** Icono del estado de agente de una pestaña (`AgentState` de serde). */
fun agentIcon(state: String?): String = when (state) {
    "NeedsInput" -> "⚠"
    "Working" -> "●"
    "Starting" -> "…"
    "Idle" -> "✓"
    "Exited" -> "■"
    else -> ""
}

/**
 * Tarjetas con la superficie de mterm y el texto normal. Sin fijarlo, Card elige el
 * texto apagado: surfaceVariant tiene el mismo color que su fondo y contentColorFor
 * lo encuentra antes.
 */
@Composable
fun mtermCardColors(): CardColors = CardDefaults.cardColors(containerColor = MtermColors.surface, contentColor = MtermColors.fg)

/** Encabezado de una sección de una pantalla: más grande que el texto que lo sigue. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MtermColors.accent, modifier = modifier.semantics { heading() })
}

/** Explicación bajo un título o un control: más pequeña y apagada. */
@Composable
fun SupportingText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MtermColors.muted, modifier = modifier)
}
