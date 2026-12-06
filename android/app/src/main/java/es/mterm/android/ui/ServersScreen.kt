package es.mterm.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import es.mterm.android.service.AgentWatchService
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import es.mterm.android.MtermApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(nav: Nav) {
    val servers by MtermApp.instance.servers.servers.collectAsState()
    val waiting by AgentWatchService.waiting.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("mterm") },
                actions = {
                    IconButton(onClick = { nav.push(Screen.Key) }) { Icon(Icons.Default.Key, "Clave del móvil") }
                    IconButton(onClick = { nav.push(Screen.Settings) }) { Icon(Icons.Default.Settings, "Ajustes") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.push(Screen.EditServer(null)) }) { Icon(Icons.Default.Add, "Añadir servidor") }
        },
    ) { pad ->
        if (servers.isEmpty()) {
            Column(Modifier.padding(pad).fillMaxSize().readableWidth().padding(ScreenMargin), verticalArrangement = Arrangement.Center) {
                Text("Sin servidores", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Text("Añade uno con +. Si solo admite claves, primero copia la clave del móvil (icono de la llave) en su ~/.ssh/authorized_keys.", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            // Abajo, sitio para el botón «+» (56 dp más su margen): sin él tapaba el último servidor.
            LazyColumn(contentPadding = PaddingValues(start = ScreenMargin, end = ScreenMargin, top = 12.dp, bottom = 12.dp + 56.dp + 16.dp), modifier = Modifier.padding(pad).readableWidth()) {
                items(servers, key = { it.id }) { s ->
                    // Card(onClick): el resaltado al pulsar respeta las esquinas redondeadas
                    // (con Modifier.clickable salía rectangular y desbordaba).
                    Card(
                        onClick = { nav.push(Screen.ServerHome(s.id)) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = CardGap),
                        colors = mtermCardColors(),
                    ) {
                        Row(Modifier.padding(CardPadding), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.label, style = MaterialTheme.typography.titleMedium)
                                Text(s.address, fontFamily = FontFamily.Monospace, color = MtermColors.muted, style = MaterialTheme.typography.bodyMedium)
                            }
                            // Lo que sabe el servicio de avisos: solo de los servidores vigilados.
                            val n = waiting[s.id] ?: 0
                            if (s.notify && n > 0) {
                                Text("⚠ $n", color = MtermColors.yellow, style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.semantics { contentDescription = needYou(n) })
                                Spacer(Modifier.width(8.dp))
                            } else if (s.notify) {
                                Icon(Icons.Default.Notifications, "Avisos activados", tint = MtermColors.muted)
                                Spacer(Modifier.width(8.dp))
                            }
                            IconButton(onClick = { nav.push(Screen.EditServer(s.id)) }) { Icon(Icons.Default.Edit, "Editar ${s.label}") }
                        }
                    }
                }
            }
        }
    }
}
