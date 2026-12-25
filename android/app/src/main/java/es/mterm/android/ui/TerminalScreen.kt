package es.mterm.android.ui

import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import android.util.Base64
import android.view.HapticFeedbackConstants
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.South
import androidx.compose.material.icons.filled.North
import androidx.compose.material.icons.filled.East
import androidx.compose.material.icons.filled.West
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.Toast
import es.mterm.android.MtermApp
import es.mterm.android.data.Layout
import es.mterm.android.session.Status
import es.mterm.android.session.Target
import es.mterm.android.session.TerminalSession
import es.mterm.android.session.friendlyError
import es.mterm.android.ui.KeyEncoder.Key
import es.mterm.android.ui.KeyEncoder.Mods

/** Modificadores de la fila de teclas extra: un toque = la siguiente tecla; pulsación larga = fijo. */
private class StickyMods {
    var ctrl by mutableStateOf(0) // 0 = no, 1 = una vez, 2 = fijo
    var alt by mutableStateOf(0)

    fun take(): Mods {
        val m = Mods(ctrl = ctrl > 0, alt = alt > 0)
        if (ctrl == 1) ctrl = 0
        if (alt == 1) alt = 0
        return m
    }
}

@Composable
fun TerminalScreen(nav: Nav, session: TerminalSession) {
    val app = MtermApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by session.status.collectAsState()
    val layout by session.layout.collectAsState()
    val singlePane by session.singlePane.collectAsState()
    val agents by session.agents.collectAsState()
    // Solo los de esta sesión: el daemon manda los de todas, pero «agent.attention» busca en
    // la abierta, y un «⚠ 1» que al pulsarlo dice «ningún agente» confunde. Los de otras
    // sesiones se ven en la ficha del servidor. Con la sesión terminada, ninguno.
    val ownSession = (session.target as? Target.Mterm)?.session
    val waitingHere = if (status is Status.Ended) 0 else agents.count { it.needsYou && it.session == ownSession }
    val fontSize by app.settings.fontSize.collectAsState()
    val mods = remember { StickyMods() }
    // Salir de un shell SSH lo cierra con todo lo que corre en él (no sobrevive como una
    // sesión de mterm): con un Atrás o un gesto de borde sin querer, preguntar antes.
    val shellAlive = session.isShell && status == Status.Connected
    var confirmLeave by remember { mutableStateOf(false) }
    val leave: () -> Unit = { if (shellAlive) confirmLeave = true else nav.pop() }
    BackHandler(enabled = shellAlive) { confirmLeave = true }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("¿Cerrar el shell?") },
            text = { Text("Lo que corre en él se termina: un shell SSH sin mterm no sigue vivo al salir.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; nav.pop() }) { Text("Cerrar", color = MtermColors.red) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Seguir") } },
        )
    }
    var showPalette by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf<ScreenText?>(null) }
    var prompt by remember { mutableStateOf<PaletteEntry?>(null) }
    // Texto con el que arranca el diálogo (al renombrar, el nombre actual de la pestaña).
    var promptInitial by remember { mutableStateOf("") }
    var confirmEntry by remember { mutableStateOf<PaletteEntry?>(null) }
    // Líneas que la vista está por encima del final (mirando el historial).
    var scrolledBack by remember { mutableIntStateOf(0) }

    // Los callbacks se crean antes que la vista: leen su foto a través de esto.
    val shown = remember { arrayOfNulls<TerminalView>(1) }
    val view = remember {
        TerminalView(context, object : TerminalView.Callbacks {
            override fun onGridSize(cols: Int, rows: Int) = session.resize(cols, rows)

            override fun onInput(data: ByteArray) {
                // Escribir con la vista en el historial: volver abajo, como en el PC.
                if ((shown[0]?.snapshot?.scrollOffset ?: 0) > 0) session.command("view.bottom")
                session.input(data)
            }

            override fun onScrollLines(lines: Int) {
                val snap = shown[0]?.snapshot ?: return
                if (snap.mouse) {
                    // El programa quiere el ratón (Claude Code, htop…): la rueda, como en la GUI
                    // de mterm. Con flechas, Claude Code recorría los mensajes anteriores.
                    val wheel = KeyEncoder.wheel(lines > 0, snap.cols / 2, snap.rows / 2, snap.mouseSgr) ?: return
                    repeat(kotlin.math.abs(lines).coerceAtMost(10)) { session.input(wheel) }
                } else if (snap.altScreen) {
                    // Pantalla alternativa (less, vim…): el dedo manda flechas.
                    val k = if (lines > 0) Key.UP else Key.DOWN
                    repeat(kotlin.math.abs(lines)) { session.input(KeyEncoder.key(k, cursorKeysApp = snap.cursorKeysApp)) }
                } else {
                    // Historial: el de mterm lo lleva el daemon; el de un shell SSH, el núcleo.
                    session.command("view.scroll $lines")
                }
            }

            override fun onFontSize(sp: Float) = app.settings.setFontSize(sp)

            override fun onLongPress() {
                showMenu = true
            }

            override fun takeMods(): Mods = mods.take()
        }).also { shown[0] = it }
    }

    LaunchedEffect(fontSize) { view.setFontSize(fontSize) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session) {
        // Solo con la app a la vista: en segundo plano no se sacan fotos (CPU y batería).
        // Al volver, el StateFlow da el último cambio y se pinta la pantalla al día.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            session.screen.collect {
                // Una foto como mucho por fotograma: con mucha salida llegan cientos de
                // frames por segundo y cada foto es una copia entera por JNI. Mientras se
                // espera, el StateFlow se queda solo con el último.
                withFrameNanos { }
                val snap = session.snapshot()
                // Sin conexión (sesión terminada) no hay foto: se deja la última a la vista en vez
                // de un bloque vacío.
                if (snap != null || view.snapshot == null) view.setSnapshot(snap)
                scrolledBack = snap?.scrollOffset ?: 0
            }
        }
    }
    // Lo que un programa del servidor quiere copiar y espera respuesta (Ajustes: «Preguntar»).
    var clipAsk by remember { mutableStateOf<String?>(null) }
    clipAsk?.let { text -> ClipboardAskDialog(session.server.label, text) { allow, always ->
        clipAsk = null
        if (always) app.settings.clipboardTrusted += session.server.id
        if (allow) copyToClipboard(context, "mterm", text, "Copiado al portapapeles", sensitive = true)
    } }
    LaunchedEffect(session) {
        // Solo con la terminal a la vista: un programa del servidor (OSC 52) no puede
        // cambiar el portapapeles mientras se usa otra app. Lo que llega en segundo
        // plano se pierde a propósito (el flujo no guarda mensajes).
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Un programa que haga sonar la campana o mande avisos en bucle no tiene el móvil
            // vibrando sin parar ni una cola de Toasts: una vibración cada 400 ms como mucho, y
            // cada aviso sustituye al anterior (el mismo texto, una vez cada 3 s).
            var lastBell = 0L
            var toast: Toast? = null
            var lastText = ""
            var lastTextAt = 0L
            session.messages.collect { m ->
                val now = android.os.SystemClock.elapsedRealtime()
                when (m) {
                    is TerminalSession.Message.Notice -> if (m.text != lastText || now - lastTextAt > 3_000) {
                        lastText = m.text
                        lastTextAt = now
                        toast?.cancel()
                        toast = Toast.makeText(context, m.text, Toast.LENGTH_SHORT).also { it.show() }
                    }
                    TerminalSession.Message.Bell -> if (now - lastBell > 400) {
                        lastBell = now
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                    // Tope de tamaño antes de decodificar (base64 de ~1 MB).
                    is TerminalSession.Message.Clipboard -> if (m.base64.length <= MAX_CLIPBOARD_B64) runCatching {
                        val text = String(Base64.decode(m.base64, Base64.DEFAULT))
                        // Cualquier programa del servidor puede mandarlo (también uno que solo se
                        // mire con `cat`): por defecto se pregunta, con lo que se va a copiar a la vista.
                        when (app.settings.clipboardAllowed(session.server.id)) {
                            true -> copyToClipboard(context, "mterm", text, "El programa copió al portapapeles", sensitive = true)
                            null -> clipAsk = text // si ya había uno esperando, vale el último
                            false -> {}
                        }
                    }
                }
            }
        }
    }
    val ended = status is Status.Ended
    LaunchedEffect(ended) { view.acceptsInput = !ended }
    // La vista raíz de la ventana, que sigue viva cuando la terminal ya no está.
    val root = LocalView.current
    DisposableEffect(Unit) {
        view.post { view.showKeyboard() }
        // Al salir (flecha Volver, otra pantalla), el teclado que abrió la terminal se va con
        // ella: si no, se queda en la ficha y en la lista, donde no hay nada que escribir.
        onDispose {
            ViewCompat.getWindowInsetsController(root)?.run {
                hide(WindowInsetsCompat.Type.ime())
                show(WindowInsetsCompat.Type.statusBars()) // por si se fue en modo compacto
            }
        }
    }

    var pasteAsk by remember { mutableStateOf<String?>(null) }
    fun paste() {
        val text = clipboardText(context)
        if (text.isNullOrEmpty()) {
            Toast.makeText(context, "El portapapeles está vacío", Toast.LENGTH_SHORT).show()
            return
        }
        val bracketed = view.snapshot?.bracketedPaste == true
        if (KeyEncoder.pasteRunsCommands(text, bracketed)) pasteAsk = text else session.input(KeyEncoder.paste(text, bracketed))
    }
    pasteAsk?.let { text ->
        val lines = text.trimEnd('\n', '\r').lines().size
        AlertDialog(
            onDismissRequest = { pasteAsk = null },
            title = { Text("¿Pegar $lines líneas?") },
            text = { Text("El programa no distingue lo pegado de lo tecleado: cada salto de línea será un Intro y puede ejecutar comandos.") },
            confirmButton = { TextButton(onClick = { pasteAsk = null; session.input(KeyEncoder.paste(text, view.snapshot?.bracketedPaste == true)) }) { Text("Pegar") } },
            dismissButton = { TextButton(onClick = { pasteAsk = null }) { Text("Cancelar") } },
        )
    }

    // «Dictar»: lo dictado se escribe como pegado (entre corchetes si el programa los pidió, y
    // sin ellos en una sola línea: un salto no puede ejecutar nada) y el Intro va aparte, un
    // momento después: Claude Code toma un Intro pegado al texto como parte de lo pegado.
    var dictating by remember { mutableStateOf(false) }
    if (dictating) DictateDialog(
        onSend = { text, enter ->
            dictating = false
            val bracketed = view.snapshot?.bracketedPaste == true
            val line = if (bracketed) text else text.replace(Regex("\\s*[\r\n]+\\s*"), " ")
            if ((view.snapshot?.scrollOffset ?: 0) > 0) session.command("view.bottom")
            if (line.isNotEmpty()) session.input(KeyEncoder.paste(line, bracketed))
            if (enter) scope.launch {
                kotlinx.coroutines.delay(150)
                session.input(KeyEncoder.key(Key.ENTER))
            }
            view.post { view.showKeyboard() }
        },
        onCancel = { dictating = false; view.post { view.showKeyboard() } },
    )

    // Lo subido se pega como texto normal: su ruta, en una sola línea.
    val startUpload = rememberUpload(session) { path -> session.input(KeyEncoder.paste(path, view.snapshot?.bracketedPaste == true)) }

    BoxWithConstraints(Modifier.fillMaxSize().background(MtermColors.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        // Con poco alto (en horizontal con el teclado abierto) no caben la barra, las pestañas
        // y la fila de teclas extra: se deja solo esta para que quede sitio a la terminal.
        val compact = maxHeight < 300.dp
        // Escribiendo con poco alto (vertical en un móvil pequeño): fuera la fila de pestañas, que
        // eran dos o tres filas de terminal. Vuelve al cerrar el teclado; mientras, «⋮» las cambia.
        val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val tight = imeOpen && maxHeight < 420.dp
        // En modo compacto la barra de estado se oculta (vuelve deslizando desde arriba): en
        // horizontal con el teclado, sus 24 dp eran fila y media de terminal.
        LaunchedEffect(compact) {
            ViewCompat.getWindowInsetsController(root)?.run {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (compact) hide(WindowInsetsCompat.Type.statusBars()) else show(WindowInsetsCompat.Type.statusBars())
            }
        }
        val name = when (val t = session.target) {
            is Target.Mterm -> t.session
            Target.Shell -> "shell"
        }
        val tabsLayout = layout.takeUnless { session.isShell }
        val waiting = waitingHere

        @Composable
        fun TabRow(l: Layout) {
            val rowState = rememberLazyListState()
            // La pestaña activa siempre a la vista (al crear una, al lanzar un agente…).
            val active = l.tabs.indexOfFirst { it.active }
            // También si cambia su título (más largo, ya no cabe donde estaba).
            // Con la anterior asomando: si la activa quedara pegada al borde, las de la
            // izquierda desaparecerían sin pista y parecería que se han cerrado.
            val peek = with(LocalDensity.current) { 40.dp.roundToPx() }
            var shownActive by remember { mutableStateOf(-1) }
            LaunchedEffect(active, l.tabs.getOrNull(active)?.title) {
                if (active < 0) return@LaunchedEffect
                if (active == shownActive) {
                    // Solo ha cambiado el título (un agente lo anima sin parar): si tras medirlo
                    // sigue cabiendo entera, no se mueve la fila.
                    withFrameNanos { }
                    val info = rowState.layoutInfo
                    val item = info.visibleItemsInfo.firstOrNull { it.index == active }
                    if (item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset) return@LaunchedEffect
                }
                shownActive = active
                rowState.animateScrollToItem(active, if (active > 0) -peek else 0)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f), state = rowState, verticalAlignment = Alignment.CenterVertically) {
                    itemsIndexed(l.tabs) { i, tab ->
                        Chip(
                            // Número, glifo y título: «1 ⚠ manu@…», que «⚠ 1» ya es la cuenta de agentes.
                            prefix = "${i + 1}",
                            text = tab.title,
                            lead = agentIcon(tab.agent).ifEmpty { null },
                            selected = tab.active,
                            color = if (tab.agent != null) agentColor(tab.agent) else null,
                            role = Role.Tab,
                            maxWidth = 160.dp,
                            desc = listOfNotNull("Pestaña ${i + 1} ${tab.title}".trim(), agentWords(tab.agent)).joinToString(", "),
                            onClick = { session.command("tab.goto ${i + 1}") },
                            onLongClick = {
                                session.command("tab.goto ${i + 1}")
                                promptInitial = tab.title
                                prompt = PaletteEntry("Renombrar pestaña", "tab.rename", "Nombre")
                            },
                        )
                    }
                    if (!singlePane && l.panes.size > 1) {
                        item { Text("panes:", color = MtermColors.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp, end = 4.dp)) }
                        itemsIndexed(l.panes.sortedWith(compareBy({ it.y }, { it.x }))) { i, p ->
                            Chip("${i + 1}", selected = p.pane == l.focus, role = Role.Tab, onClick = { session.command("pane.focus_id ${p.pane}") })
                        }
                    }
                }
                // Fijo a la derecha, fuera del scroll: siempre a la vista y de 48 dp.
                IconButton(onClick = { session.command("tab.new") }) { Icon(Icons.Default.Add, "Nueva pestaña") }
                if (singlePane) {
                    // Solo llega el pane enfocado: moverse por los splits por dirección. Un solo
                    // botón que despliega las cuatro, para no quitarle media fila a las pestañas.
                    // Si el daemon dice cuántos hay (pane-nav): «2/3», y solo las direcciones
                    // con vecino; con un único pane, nada que cambiar.
                    var paneMenu by remember { mutableStateOf(false) }
                    val nav by session.paneNav.collectAsState()
                    if (nav?.let { it.count > 1 } != false) Box {
                        Chip(
                            nav?.let { "${it.index}/${it.count}" } ?: "", selected = paneMenu, color = MtermColors.accent, icon = Icons.Default.OpenWith,
                            desc = "Cambiar de pane" + (nav?.let { ", pane ${it.index} de ${it.count}" } ?: ""), onClick = { paneMenu = true },
                        )
                        DropdownMenu(expanded = paneMenu, onDismissRequest = { paneMenu = false }) {
                            for ((icon, dir, label) in listOf(
                                Triple(Icons.Default.West, "left", "a la izquierda"), Triple(Icons.Default.South, "down", "abajo"),
                                Triple(Icons.Default.North, "up", "arriba"), Triple(Icons.Default.East, "right", "a la derecha"),
                            ).filter { nav?.has(it.second) != false }) {
                                DropdownMenuItem(
                                    text = { Text(if (dir == "left" || dir == "right") "Pane $label" else "Pane de $label") },
                                    leadingIcon = { Icon(icon, null, tint = MtermColors.accent) },
                                    onClick = {
                                        paneMenu = false
                                        val before = layout?.focus
                                        if (session.command("pane.focus $dir") && before != null) {
                                            // El daemon no responde nada si no hay vecino en esa
                                            // dirección: si el foco no cambia, decirlo en vez de
                                            // dejar dudando de si el toque ha fallado.
                                            scope.launch {
                                                // El layout nuevo llega en una ida y vuelta: con 8 s
                                                // el aviso tardaba tanto que no parecía respuesta al toque.
                                                val moved = withTimeoutOrNull(2500) { session.layout.first { it != null && it.focus != before } }
                                                if (moved == null && session.connected) Toast.makeText(context, "No hay ningún pane $label", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        Column(Modifier.fillMaxSize()) {
            // Barra superior: volver, título y pestañas. Sin sitio, se queda fuera: «⋮» pasa
            // a la fila de teclas extra y se vuelve con el botón Atrás.
            if (!compact) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(MtermColors.surface)) {
                    IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
                    Column(Modifier.weight(1f)) {
                        Text("$name · ${session.server.label}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        PaneTitle(session)
                    }
                    if (waiting > 0) {
                        TextButton(
                            onClick = { session.command("agent.attention") },
                            modifier = Modifier.semantics { contentDescription = needYou(waiting) },
                        ) { Text("⚠ $waiting", color = MtermColors.yellow) }
                    }
                    IconButton(onClick = { showPalette = true }) { Icon(Icons.Default.MoreVert, "Comandos") }
                }
                // Con la sesión terminada, pestañas y teclas ya no pueden hacer nada: fuera.
                if (!ended && !tight) tabsLayout?.let { TabRow(it) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                // Encima de la terminal y no en la columna: si no, cada corte le quitaba filas y
                // al volver se las devolvía (dos redimensiones del programa remoto, texto saltando).
                StatusBanner(status, compact, onRetry = { session.retry() }, onBack = leave, modifier = Modifier.align(Alignment.TopCenter))
                // En el historial, que se note y que se pueda volver al final de un toque.
                if (scrolledBack > 0) {
                    Text(
                        "↓ Abajo ($scrolledBack ${if (scrolledBack == 1) "línea" else "líneas"})",
                        color = MtermColors.bg,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MtermColors.accent)
                            .clickable(role = Role.Button) { session.command("view.bottom") }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
            if (!ended) ExtraKeys(
                mods, onKey = { view.sendKey(it) }, onText = { session.input(KeyEncoder.text(it, mods.take())) }, onPaste = ::paste,
                onDictate = { dictating = true },
                onMenu = if (compact) ({ showPalette = true }) else null,
                waiting = if (compact) waiting else 0, onAttention = { session.command("agent.attention") },
            )
        }
    }

    if (showMenu) {
        AlertDialog(
            onDismissRequest = { showMenu = false },
            title = { Text("Texto") },
            text = {
                Column {
                    TextButton(onClick = { showMenu = false; paste() }) { Text("Pegar") }
                    TextButton(onClick = { showMenu = false; copyToClipboard(context, "pantalla", session.screenText(), sensitive = true) }) { Text("Copiar toda la pantalla") }
                    TextButton(onClick = { showMenu = false; showText = session.selectableText() }) { Text("Seleccionar texto…") }
                }
            },
            confirmButton = { TextButton(onClick = { showMenu = false }) { Text("Cancelar") } },
        )
    }
    showText?.let { screen ->
        var unwrap by remember(screen) { mutableStateOf(true) }
        val text = if (unwrap) screen.unwrapped else screen.raw
        AlertDialog(
            onDismissRequest = { showText = null },
            // Casi todo el ancho: con el de serie (280 dp) casi ninguna línea de la terminal
            // cabía y había que desplazarse en los dos ejes para seleccionar.
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.fillMaxWidth(0.95f),
            title = { Text("Selecciona y copia") },
            text = {
                // Sin reajustar las líneas: lo que se ve es lo que se copia. Se abre por el
                // final, como la terminal: lo que se quiere copiar suele ser lo último (un
                // error, la respuesta de un agente), y sin las filas vacías de debajo del prompt.
                val vertical = rememberScrollState()
                LaunchedEffect(vertical.maxValue) { vertical.scrollTo(vertical.maxValue) }
                Column {
                    // Unir es una deducción: si se equivoca, aquí está la pantalla tal cual.
                    if (screen.unwrapped != screen.raw) SwitchRow("Unir líneas partidas", null, unwrap) { unwrap = it }
                    SensitiveClipboard {
                        SelectionContainer(Modifier.verticalScroll(vertical).horizontalScroll(rememberScrollState())) {
                            Text(text.trimEnd(), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MtermColors.fg, softWrap = false)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showText = null }) { Text("Cerrar") } },
        )
    }
    if (showPalette) {
        Palette(
            shell = session.isShell,
            waiting = waitingHere,
            onPick = { e ->
                showPalette = false
                when {
                    e.command == "paste" -> paste()
                    e.command == "upload" -> startUpload()
                    e.command == "dictate" -> dictating = true
                    e.command == "copy" -> copyToClipboard(context, "pantalla", session.screenText(), sensitive = true)
                    e.command == "select" -> showText = session.selectableText()
                    e.command == "font+" -> app.settings.setFontSize(fontSize + 1)
                    e.command == "font-" -> app.settings.setFontSize(fontSize - 1)
                    e.argLabel != null -> {
                        promptInitial = if (e.command == "tab.rename") layout?.tabs?.firstOrNull { it.active }?.title.orEmpty() else ""
                        prompt = e
                    }
                    e.confirm != null -> confirmEntry = e
                    else -> session.command(e.command)
                }
            },
            onDismiss = { showPalette = false },
        )
    }
    confirmEntry?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmEntry = null },
            title = { Text("¿${e.label}?") },
            text = { Text(e.confirm ?: "") },
            confirmButton = {
                TextButton(onClick = { confirmEntry = null; session.command(e.command) }) { Text(e.label, color = MtermColors.red) }
            },
            dismissButton = { TextButton(onClick = { confirmEntry = null }) { Text("Cancelar") } },
        )
    }
    prompt?.let { e ->
        TextPrompt(
            e.label.removeSuffix("…"), e.argLabel ?: "", help = e.help,
            // El verbo de la entrada (Renombrar, Buscar, Lanzar) en el botón, y renombrar parte del nombre actual.
            confirm = e.label.substringBefore(' '),
            initial = promptInitial,
            wrap = e.command == "agent.launch",
            onDone = {
            prompt = null
            if (!session.command("${e.command} ${it.trim()}") && session.connected) Toast.makeText(context, "No se entendió el comando", Toast.LENGTH_SHORT).show()
        }, onCancel = { prompt = null })
    }
}

@Composable
private fun StatusBanner(status: Status, compact: Boolean, onRetry: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val (text, color, action) = when (status) {
        Status.Connected -> return
        Status.Connecting -> Triple("Conectando…", MtermColors.muted, null)
        is Status.Reconnecting -> Triple("Reconectando (${friendlyError(status.reason) ?: status.reason})…", MtermColors.yellow, "Reintentar" to onRetry)
        is Status.Ended -> Triple(status.reason, MtermColors.muted, "Volver" to onBack)
        is Status.Failed -> Triple(
            when (status.kind) {
                "auth" -> "El servidor no acepta la clave del móvil"
                "hostkey-changed" -> "¡La clave del servidor ha cambiado! (${status.message})"
                "hostkey-unknown" -> "Servidor sin verificar: entra desde su ficha para aceptar la huella"
                else -> friendlyError(status.message)?.let { "No se pudo conectar: $it" } ?: status.message
            },
            MtermColors.red,
            "Reintentar" to onRetry,
        )
    }
    // Fondo de superficie (con un fondo teñido el rojo y el gris no llegaban a 4,5:1) y
    // una franja del color del estado a la izquierda.
    Row(
        modifier.fillMaxWidth().background(MtermColors.surface)
            .drawBehind { drawRect(color, size = Size(4.dp.toPx(), size.height)) }
            .padding(horizontal = 12.dp, vertical = if (compact) 0.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = if (compact) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        action?.let { (label, f) ->
            // Con poco alto, un botón más bajo que el mínimo de Material (sigue siendo ancho).
            if (compact) Text(label, color = MtermColors.accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable(role = Role.Button, onClick = f).padding(horizontal = 12.dp, vertical = 6.dp))
            else TextButton(onClick = f) { Text(label) }
        }
    }
}

internal fun needYou(n: Int) = if (n == 1) "1 agente te necesita" else "$n agentes te necesitan"

@Composable
private fun Chip(
    text: String,
    selected: Boolean,
    color: Color? = null,
    role: Role? = null,
    desc: String? = null,
    /** Glifo de estado delante del texto, en [color]. */
    lead: String? = null,
    /** Delante del glifo (el número de pestaña), en el color del texto. */
    prefix: String? = null,
    icon: ImageVector? = null,
    maxWidth: Dp = Dp.Unspecified,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Box(
        Modifier.padding(horizontal = 2.dp)
            // TalkBack: cuál es la pestaña o el pane actual, y qué es (los glifos no se leen bien).
            .semantics(mergeDescendants = desc != null) {
                if (role != null) { this.role = role; this.selected = selected }
                if (desc != null) contentDescription = desc
            }
            // Ancho mínimo de dedo; máximo para que un título largo no se coma la fila. El área
            // que se pulsa mide 48 dp de alto aunque la píldora que se ve sea más baja.
            .widthIn(min = 48.dp, max = maxWidth)
            .heightIn(min = 48.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
      Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) MtermColors.accent.copy(alpha = 0.25f) else MtermColors.surface)
            .widthIn(min = 48.dp, max = maxWidth)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
      ) {
        if (icon != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = color ?: MtermColors.fg, modifier = Modifier.size(20.dp))
                if (text.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    Text(text, style = MaterialTheme.typography.labelLarge, color = MtermColors.fg, maxLines = 1)
                }
            }
        } else {
            // Seleccionada, el texto va en el color normal (el de estado no se lee sobre el
            // fondo de selección) y el estado lo dice el glifo.
            val textColor = if (selected) MtermColors.fg else color ?: MtermColors.muted
            val label = buildAnnotatedString {
                // Separadas por espacios, sin dejar uno colgando si el título está vacío.
                if (prefix != null) append(prefix)
                if (lead != null) {
                    if (length > 0) append(" ")
                    withStyle(SpanStyle(color = color ?: textColor)) { append(lead) }
                }
                if (text.isNotEmpty()) {
                    if (length > 0) append(" ")
                    append(text)
                }
            }
            Text(label, style = MaterialTheme.typography.labelLarge, color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
}

// ───────────────────────────── Teclas extra ─────────────────────────────

@Composable
private fun ExtraKeys(
    mods: StickyMods,
    onKey: (Key) -> Unit,
    onText: (String) -> Unit,
    onPaste: () -> Unit,
    onDictate: () -> Unit,
    onMenu: (() -> Unit)? = null,
    waiting: Int = 0,
    onAttention: () -> Unit = {},
) {
    @Composable
    fun K(label: String, active: Int = 0, desc: String? = null, mod: Boolean = false, icon: ImageVector? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
        Box(
            Modifier.padding(2.dp)
                .then(if (desc != null) Modifier.semantics { contentDescription = desc } else Modifier)
                // Ctrl y Alt: se oye si están puestos para la próxima tecla o fijos.
                .then(
                    if (mod) Modifier.semantics {
                        stateDescription = when (active) { 2 -> "fijo"; 1 -> "activo para la próxima tecla"; else -> "desactivado" }
                    } else Modifier,
                )
                // Todas iguales y de dedo: las flechas medían 35-40 dp según el glifo. Y todas
                // de la altura de la fila, que con letra grande el texto crece y los iconos no.
                .widthIn(min = 48.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(6.dp))
                .background(
                    when (active) {
                        2 -> MtermColors.accent
                        // Puesto para la próxima tecla: más tenue que el fijo, pero con el texto
                        // claro legible encima (5,8:1; al 45 % se quedaba en 4,1:1).
                        1 -> MtermColors.accent.copy(alpha = 0.35f)
                        else -> MtermColors.surface
                    }
                )
                // Rol de botón: TalkBack las anunciaba como texto suelto.
                .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLong)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            // Las flechas como iconos: el glifo monoespaciado salía de 8×3 dp.
            if (icon != null) Icon(icon, null, tint = MtermColors.fg, modifier = Modifier.size(20.dp))
            else Text(label, fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = if (active == 2) MtermColors.bg else MtermColors.fg)
        }
    }
    Column(Modifier.fillMaxWidth().background(MtermColors.bg)) {
        HorizontalDivider(color = MtermColors.surface)
        Row(Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min).padding(2.dp)) {
            onMenu?.let { K("⋮", desc = "Comandos", onClick = it) }
            if (waiting > 0) K("⚠$waiting", desc = needYou(waiting), onClick = onAttention)
            // Al principio, a mano: es para dictarle a un agente, sin buscar la tecla.
            K("Dictar", icon = Icons.Default.Mic, desc = "Dictar", onClick = onDictate)
            K("Esc") { onKey(Key.ESC) }
            K("Ctrl", mods.ctrl, mod = true, onLong = { mods.ctrl = if (mods.ctrl == 2) 0 else 2 }) { mods.ctrl = if (mods.ctrl == 0) 1 else 0 }
            K("Alt", mods.alt, mod = true, onLong = { mods.alt = if (mods.alt == 2) 0 else 2 }) { mods.alt = if (mods.alt == 0) 1 else 0 }
            K("Tab") { onKey(Key.TAB) }
            K("←", icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft, desc = "Cursor a la izquierda") { onKey(Key.LEFT) }
            K("↓", icon = Icons.Default.KeyboardArrowDown, desc = "Cursor abajo") { onKey(Key.DOWN) }
            K("↑", icon = Icons.Default.KeyboardArrowUp, desc = "Cursor arriba") { onKey(Key.UP) }
            K("→", icon = Icons.AutoMirrored.Filled.KeyboardArrowRight, desc = "Cursor a la derecha") { onKey(Key.RIGHT) }
            for (c in listOf("|", "~", "/", "-", "_", "*", "&", ";", "$", "'", "\"", "`", "<", ">", "{", "}", "[", "]")) K(c) { onText(c) }
            K("Inicio") { onKey(Key.HOME) }
            K("Fin") { onKey(Key.END) }
            K("RePág") { onKey(Key.PAGE_UP) }
            K("AvPág") { onKey(Key.PAGE_DOWN) }
            K("Supr") { onKey(Key.DELETE) }
            K("Pegar") { onPaste() }
            for ((i, f) in listOf(Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12).withIndex()) K("F${i + 1}") { onKey(f) }
        }
    }
}

// ───────────────────────────── Paleta ─────────────────────────────

/** Una entrada de la paleta. Con `argLabel`, pide un argumento antes de ejecutar. */
/** Con [confirm], la orden destruye algo (procesos incluidos) y se pregunta antes. */
private data class PaletteEntry(
    val label: String,
    val command: String,
    val argLabel: String? = null,
    val help: String? = null,
    val mtermOnly: Boolean = true,
    val confirm: String? = null,
    /** Grupo con el que sale en la paleta (subtítulo y separador). */
    val group: String = "",
)

/** La pantalla para seleccionar: con las líneas que partió el agente unidas, y tal cual. */
private data class ScreenText(val unwrapped: String, val raw: String)

private fun TerminalSession.selectableText() = ScreenText(screenText(), screenText(unwrap = false))

/** ¿Copiar lo que manda un programa? Con una muestra de lo que se copiaría. */
@Composable
private fun ClipboardAskDialog(server: String, text: String, onAnswer: (allow: Boolean, always: Boolean) -> Unit) {
    // Los caracteres de control no se ven: un punto en su lugar, para que no se cuele nada escondido.
    val shown = text.take(400).map { if (it == '\n' || it == '\t' || !it.isISOControl()) it else '·' }.joinToString("")
        .lines().take(8).joinToString("\n")
    val more = text.length > shown.length
    AlertDialog(
        onDismissRequest = { onAnswer(false, false) },
        title = { Text("¿Copiar al portapapeles?") },
        text = {
            Column {
                Text("Un programa de $server quiere copiar ${text.length} ${if (text.length == 1) "carácter" else "caracteres"}:")
                Spacer(Modifier.height(8.dp))
                Text(
                    shown + if (more) "\n…" else "",
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(MtermColors.surface).padding(8.dp),
                )
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { onAnswer(true, false) }) { Text("Copiar") }
                TextButton(onClick = { onAnswer(true, true) }) { Text("Siempre en este servidor") }
            }
        },
        dismissButton = { TextButton(onClick = { onAnswer(false, false) }) { Text("No") } },
    )
}

/** Lo más que se acepta de un programa para el portapapeles (OSC 52), en base64. */
private const val MAX_CLIPBOARD_B64 = 1_400_000

private val PALETTE = listOf(
    PaletteEntry("Pegar", "paste", mtermOnly = false, group = "Texto"),
    PaletteEntry("Dictar…", "dictate", mtermOnly = false, group = "Texto"),
    PaletteEntry("Copiar toda la pantalla", "copy", mtermOnly = false, group = "Texto"),
    PaletteEntry("Seleccionar texto…", "select", mtermOnly = false, group = "Texto"),
    PaletteEntry("Letra más grande", "font+", mtermOnly = false, group = "Texto"),
    PaletteEntry("Letra más pequeña", "font-", mtermOnly = false, group = "Texto"),
    PaletteEntry("Subir fichero…", "upload", mtermOnly = false, group = "Ficheros"),
    PaletteEntry("Agente que te necesita", "agent.attention", group = "Agentes"),
    PaletteEntry("Lanzar agente…", "agent.launch", "Perfil y petición", "Por ejemplo: claude arregla los tests\nCon --worktree=nombre, en un worktree aparte.", group = "Agentes"),
    PaletteEntry("Nueva pestaña", "tab.new", group = "Pestañas"),
    PaletteEntry("Pestaña siguiente", "tab.next", group = "Pestañas"),
    PaletteEntry("Pestaña anterior", "tab.prev", group = "Pestañas"),
    PaletteEntry("Renombrar pestaña…", "tab.rename", "Nombre", group = "Pestañas"),
    PaletteEntry("Cerrar pestaña", "tab.close", confirm = "Se cierran la pestaña y todo lo que corre en ella.", group = "Pestañas"),
    PaletteEntry("Dividir a la derecha", "pane.split_right", group = "Panes"),
    PaletteEntry("Dividir hacia abajo", "pane.split_down", group = "Panes"),
    PaletteEntry("Zoom del pane", "pane.zoom", group = "Panes"),
    PaletteEntry("Mover el pane a una pestaña nueva", "pane.break", group = "Panes"),
    PaletteEntry("Cerrar pane", "pane.close", confirm = "Se cierra el pane y lo que corre en él.", group = "Panes"),
    PaletteEntry("Buscar en el historial…", "view.search", "Texto", group = "Historial"),
    PaletteEntry("Buscar siguiente", "view.search_next", group = "Historial"),
    PaletteEntry("Ir abajo del historial", "view.bottom", mtermOnly = false, group = "Historial"),
)

@Composable
private fun Palette(shell: Boolean, waiting: Int, onPick: (PaletteEntry) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Comandos") },
        text = {
            // Por grupos, con subtítulo y separador: 20 órdenes sueltas costaban de recorrer y
            // no se notaba que la lista seguía. Lo que destruye va al final de su grupo, en rojo.
            LazyColumn {
                PALETTE.filter { !shell || !it.mtermOnly }.groupBy { it.group }.entries.forEachIndexed { gi, (group, entries) ->
                    item(key = "g$group") {
                        if (gi > 0) HorizontalDivider(Modifier.padding(top = 4.dp), color = MtermColors.muted.copy(alpha = 0.35f))
                        Text(
                            group, style = MaterialTheme.typography.labelMedium, color = MtermColors.accent,
                            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp).semantics { heading() },
                        )
                    }
                    items(entries, key = { it.command }) { e ->
                        // Ir al agente que espera, solo si hay alguno (y cuántos).
                        val attention = e.command == "agent.attention"
                        val enabled = !attention || waiting > 0
                        val label = when {
                            !attention -> e.label
                            waiting > 0 -> "${e.label} ($waiting)"
                            else -> "Ningún agente te necesita ahora"
                        }
                        if (enabled) {
                            TextButton(onClick = { onPick(e) }, modifier = Modifier.fillMaxWidth()) {
                                Text(label, modifier = Modifier.fillMaxWidth(), color = if (e.confirm != null) MtermColors.red else Color.Unspecified)
                            }
                        } else {
                            // Es información, no un botón apagado: en gris legible (4,6:1), no en
                            // el de «desactivado» (2,8:1), y alineado con el texto de los botones.
                            Text(
                                label, color = MtermColors.muted, style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(ButtonDefaults.TextButtonContentPadding).wrapContentHeight(Alignment.CenterVertically),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}

/** Subtítulo con el título del pane: en su propio composable, para que un título animado no recomponga toda la pantalla. */
@Composable
private fun PaneTitle(session: TerminalSession) {
    val title by session.title.collectAsState()
    title?.let { Text(it, color = MtermColors.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
