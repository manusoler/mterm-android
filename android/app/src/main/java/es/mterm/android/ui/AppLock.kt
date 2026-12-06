package es.mterm.android.ui

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import es.mterm.android.data.Settings

/**
 * Bloqueo opcional de la app (ajuste, apagado por defecto): al volver tras más de
 * [GRACE_MS] fuera, o al arrancar, hay que desbloquear con la huella, la cara o el
 * bloqueo del móvil. Las conexiones siguen vivas debajo; lo que se tapa es la pantalla
 * y el teclado (no se compone nada que pueda recibir teclas).
 */
object AppLock {
    const val GRACE_MS = 5 * 60_000L

    var locked by mutableStateOf(false)
        private set

    /** Cuándo se dejó de ver la app (0: nunca vista en este proceso). */
    private var hiddenAt = 0L
    /** Se salió de la app (o el proceso acaba de arrancar) y no se ha vuelto aún. */
    private var away = true

    /** El móvil tiene bloqueo de pantalla: sin él no hay con qué desbloquear. */
    fun available(context: Context) = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    fun onStart(context: Context, settings: Settings) {
        if (!away) return
        away = false
        val long = hiddenAt == 0L || SystemClock.elapsedRealtime() - hiddenAt > GRACE_MS
        if (settings.appLock && long && available(context)) locked = true
    }

    /** No con un cambio de configuración (girar la pantalla no es irse de la app). */
    fun onStop() {
        away = true
        if (!locked) hiddenAt = SystemClock.elapsedRealtime()
    }

    fun unlocked() {
        locked = false
    }
}

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    // Al aparecer, se pide ya: es a lo que se viene. Si se cancela, queda el botón.
    LaunchedEffect(Unit) { onUnlock() }
    Column(
        Modifier.fillMaxSize().background(MtermColors.bg).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Lock, null, tint = MtermColors.accent, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(16.dp))
        Text("mterm está bloqueada", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        SupportingText("Las sesiones siguen abiertas.")
        Spacer(Modifier.height(24.dp))
        Button(onClick = onUnlock) { Text("Desbloquear", textAlign = TextAlign.Center) }
    }
}
