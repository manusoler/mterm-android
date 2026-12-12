package es.mterm.android.ui

import android.os.Bundle
import android.widget.OverScroller
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewTreeObserver
import android.widget.EditText
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import es.mterm.android.core.Snapshot
import es.mterm.android.ui.KeyEncoder.Key
import es.mterm.android.ui.KeyEncoder.Mods
import kotlin.math.abs
import kotlin.math.max

/**
 * Pinta una [Snapshot] y recoge teclado y gestos.
 *
 * Pinta con un `Canvas` normal: fondos por tramos del mismo color y texto por
 * tramos ASCII del mismo estilo (lo que no es ASCII, celda a celda, para que una
 * fuente de respaldo con otro ancho no descuadre la fila).
 */
@SuppressLint("ViewConstructor")
class TerminalView(context: Context, private val callbacks: Callbacks) : View(context) {

    interface Callbacks {
        /** Tamaño en celdas al medir o cambiar la letra. */
        fun onGridSize(cols: Int, rows: Int)
        fun onInput(data: ByteArray)
        /** Desplazamiento con el dedo, en líneas (positivo = hacia atrás). */
        fun onScrollLines(lines: Int)
        fun onFontSize(sp: Float)
        fun onLongPress()
        /** Modificadores de la fila de teclas extra (se consumen al usarse). */
        fun takeMods(): Mods
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val glyph = CharArray(2)
    private val glyphWidth = HashMap<Int, Float>()
    private val bgPaint = Paint()
    private var cellW = 1f
    /** Margen a izquierda y derecha: el primer carácter no toca el borde (ni las esquinas curvas). */
    private var padX = 4 * resources.displayMetrics.density
    private var cellH = 1f
    private var baseline = 0f
    private var fontSp = 13f
    /** La foto que se está pintando (también para leer los modos sin pedir otra). */
    var snapshot: Snapshot? = null
        private set
    var defaultBg: Int = 0xff1e1e2e.toInt()
    var cursorColor: Int = 0xffd8d8d8.toInt()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setFontSize(fontSp)
    }

    /** [report] `false` mientras dura el pellizco: la pty remota se redimensiona una vez, al soltar. */
    fun setFontSize(sp: Float, report: Boolean = true) {
        fontSp = sp
        textPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        cellW = textPaint.measureText("M")
        val fm = textPaint.fontMetrics
        cellH = (fm.descent - fm.ascent).let { kotlin.math.ceil(it) }
        baseline = -fm.ascent
        glyphWidth.clear()
        if (report) reportSize(width, height)
        invalidate()
    }

    /**
     * Otra densidad o escala de letra del sistema con la vista viva (la actividad no se
     * recrea: declara `density` y `fontScale` en configChanges): se vuelve a medir con las nuevas.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        padX = 4 * resources.displayMetrics.density
        setFontSize(fontSp)
    }

    fun setSnapshot(s: Snapshot?) {
        snapshot = s
        invalidate()
    }

    private fun reportSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        callbacks.onGridSize(max(1, ((w - 2 * padX) / cellW).toInt()), max(1, (h / cellH).toInt()))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = reportSize(w, h)

    override fun onDraw(canvas: Canvas) {
        // Dentro de un AndroidView de Compose el lienzo no está recortado a la
        // vista: sin esto, una pantalla con más filas de las que caben (otro
        // cliente manda en el tamaño) se pinta encima de lo de alrededor.
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        bgPaint.color = defaultBg
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        canvas.translate(padX, 0f)
        snapshot?.let { drawSnapshot(canvas, it) }
        canvas.restore()
    }

    /**
     * Primera fila que se ve: si la pantalla tiene más filas de las que caben,
     * la vista sigue al cursor (o enseña la parte de abajo si está oculto),
     * que es donde pasan las cosas.
     */
    private fun firstVisibleRow(s: Snapshot): Int {
        val fit = max(1, (height / cellH).toInt())
        if (s.rows <= fit) return 0
        val anchor = if (s.cursorRow in 0 until s.rows) s.cursorRow else s.rows - 1
        return (anchor - fit + 1).coerceIn(0, s.rows - fit)
    }

    private fun drawSnapshot(canvas: Canvas, s: Snapshot) {
        val cols = s.cols
        val sb = StringBuilder()
        val top = firstVisibleRow(s)
        val last = minOf(s.rows, top + (height / cellH).toInt() + 1)
        canvas.translate(0f, -top * cellH)
        for (r in top until last) {
            val y = r * cellH
            // Fondos por tramos.
            var c = 0
            while (c < cols) {
                val bg = s.bg(r * cols + c)
                var e = c + 1
                while (e < cols && s.bg(r * cols + e) == bg) e++
                if (bg != defaultBg) {
                    bgPaint.color = bg
                    canvas.drawRect(c * cellW, y, e * cellW, y + cellH, bgPaint)
                }
                c = e
            }
            // Texto por tramos.
            c = 0
            while (c < cols) {
                val i = r * cols + c
                val ch = s.char(i)
                if (ch == 0 || ch == ' '.code) { c++; continue }
                val fg = s.fg(i)
                val attrs = s.attrs(i)
                style(fg, attrs)
                if (ch < 0x80 && attrs and Snapshot.ATTR_WIDE == 0) {
                    sb.setLength(0)
                    var e = c
                    while (e < cols) {
                        val j = r * cols + e
                        val cj = s.char(j)
                        if (cj >= 0x80 || cj == 0 || s.fg(j) != fg || s.attrs(j) != attrs) break
                        sb.append(cj.toChar())
                        e++
                    }
                    canvas.drawText(sb, 0, sb.length, c * cellW, y + baseline, textPaint)
                    decorate(canvas, attrs, c, e, y)
                    c = e
                } else {
                    val n = Character.toChars(ch, glyph, 0)
                    val wide = attrs and Snapshot.ATTR_WIDE != 0
                    val span = if (wide) 2 else 1
                    // Centrado en su hueco: los glifos de respaldo no miden lo mismo que la monoespaciada.
                    // El ancho se guarda por carácter (y negrita): medir cada celda en cada fotograma cuesta.
                    val key = (ch shl 1) or (attrs and Snapshot.ATTR_BOLD != 0).compareTo(false)
                    val w = glyphWidth.getOrPut(key) { textPaint.measureText(glyph, 0, n) }
                    canvas.drawText(glyph, 0, n, c * cellW + (span * cellW - w) / 2, y + baseline, textPaint)
                    decorate(canvas, attrs, c, c + span, y)
                    c += span
                }
            }
        }
        // Cursor: bloque con el carácter en el color del fondo.
        if (s.cursorRow in 0 until s.rows && s.cursorCol in 0 until cols) {
            val i = s.cursorRow * cols + s.cursorCol
            val x = s.cursorCol * cellW
            val y = s.cursorRow * cellH
            bgPaint.color = cursorColor
            if (hasFocus()) {
                canvas.drawRect(x, y, x + cellW, y + cellH, bgPaint)
                val ch = s.char(i)
                if (ch > ' '.code) {
                    style(s.bg(i), s.attrs(i))
                    canvas.drawText(glyph, 0, Character.toChars(ch, glyph, 0), x, y + baseline, textPaint)
                }
            } else {
                bgPaint.style = Paint.Style.STROKE
                canvas.drawRect(x + 1, y + 1, x + cellW - 1, y + cellH - 1, bgPaint)
                bgPaint.style = Paint.Style.FILL
            }
        }
    }

    private fun style(fg: Int, attrs: Int) {
        textPaint.color = if (attrs and Snapshot.ATTR_DIM != 0) (fg and 0x00ffffff) or 0x99000000.toInt() else fg
        textPaint.isFakeBoldText = attrs and Snapshot.ATTR_BOLD != 0
        textPaint.textSkewX = if (attrs and Snapshot.ATTR_ITALIC != 0) -0.2f else 0f
    }

    private fun decorate(canvas: Canvas, attrs: Int, from: Int, to: Int, y: Float) {
        if (attrs and Snapshot.ATTR_UNDERLINE != 0) {
            val ly = y + cellH - 2
            canvas.drawLine(from * cellW, ly, to * cellW, ly, textPaint)
        }
        if (attrs and Snapshot.ATTR_STRIKE != 0) {
            val ly = y + cellH / 2
            canvas.drawLine(from * cellW, ly, to * cellW, ly, textPaint)
        }
    }

    // ───────────────────────────── Accesibilidad ─────────────────────────────

    /** Las filas que se ven, como texto (para TalkBack y compañía). */
    private fun visibleText(s: Snapshot): String {
        val top = firstVisibleRow(s)
        val last = minOf(s.rows, top + max(1, (height / cellH).toInt()))
        val sb = StringBuilder()
        for (r in top until last) {
            val line = StringBuilder()
            for (c in 0 until s.cols) {
                val ch = s.char(r * s.cols + c)
                if (ch != 0) line.appendCodePoint(ch)
            }
            sb.append(line.trimEnd()).append('\n')
        }
        return sb.trimEnd().toString()
    }

    /**
     * Con valor, la vista es solo una muestra (Ajustes): TalkBack la lee con esta descripción y
     * no como un campo de texto editable.
     */
    var previewDescription: String? = null

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        previewDescription?.let {
            info.contentDescription = it
            return
        }
        // Un campo de texto: recibe el teclado y su contenido es la pantalla.
        info.className = EditText::class.java.name
        info.hintText = "Terminal"
        info.text = snapshot?.let(::visibleText).orEmpty()
        // Lo que con el dedo son gestos (tocar → teclado, mantener → menú Texto, arrastrar →
        // historial), para TalkBack como acciones: doble toque, doble toque mantenido y
        // desplazamiento.
        info.isClickable = true
        info.isLongClickable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "abrir el teclado"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "seleccionar y copiar"))
        val s = snapshot
        if (s != null && !s.altScreen) {
            info.isScrollable = true
            if (s.scrollOffset < s.scrollbackLen) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (s.scrollOffset > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (previewDescription == null) {
            // Una pantalla menos una línea, para no perder el hilo entre página y página.
            val page = max(1, (height / cellH).toInt() - 1)
            when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> { showKeyboard(); return true }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> { callbacks.onLongPress(); return true }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { callbacks.onScrollLines(page); return true }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { callbacks.onScrollLines(-page); return true }
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    // ───────────────────────────── Gestos ─────────────────────────────

    private var scrollAcc = 0f
    private var scaling = false

    /** Inercia tras un deslizamiento rápido por el historial. */
    private val flinger = OverScroller(context)
    private var flingLastY = 0

    private val flingStep = object : Runnable {
        override fun run() {
            if (!flinger.computeScrollOffset()) return
            val y = flinger.currY
            val dy = y - flingLastY
            // En un extremo del historial no hay más que ver: parar en vez de seguir mandando.
            val s = snapshot
            if (s != null && ((dy < 0 && s.scrollOffset == 0) || (dy > 0 && s.scrollOffset >= s.scrollbackLen))) {
                flinger.forceFinished(true)
                return
            }
            scrollLines(dy.toFloat())
            flingLastY = y
            postOnAnimation(this)
        }
    }

    /** Acumula [dy] píxeles (positivo = hacia abajo, ver lo anterior) y manda líneas enteras. */
    private fun scrollLines(dy: Float) {
        scrollAcc += dy
        val lines = (scrollAcc / cellH).toInt()
        if (lines != 0) {
            scrollAcc -= lines * cellH
            callbacks.onScrollLines(lines)
        }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            showKeyboard()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling || abs(dx) > abs(dy) * 2) return false
            // Arrastrar hacia abajo = ver lo anterior.
            scrollLines(-dy)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            // En la pantalla alternativa o con ratón el dedo manda teclas: ahí, sin inercia.
            if (scaling || snapshot?.altScreen == true || snapshot?.mouse == true || abs(vx) > abs(vy) * 2) return false
            flingLastY = 0
            flinger.fling(0, 0, 0, vy.toInt(), 0, 0, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
            postOnAnimation(flingStep)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!scaling) callbacks.onLongPress()
        }
    })

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var startSp = 0f

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaling = true
            startSp = fontSp
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val sp = (fontSp * detector.scaleFactor).coerceIn(7f, 28f)
            if (abs(sp - fontSp) >= 0.5f) setFontSize(sp, report = false)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            scaling = false
            if (fontSp != startSp) {
                reportSize(width, height)
                callbacks.onFontSize(fontSp)
            }
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // Tocar para la inercia, como en cualquier lista.
            flinger.forceFinished(true)
            removeCallbacks(flingStep)
            scrollAcc = 0f
        }
        gestures.onTouchEvent(event)
        return true
    }

    /**
     * ¿Quiere el usuario el teclado? Se apunta en cada layout (abrir u ocultar el teclado
     * redimensiona la ventana) mientras esta ventana tiene el foco: lo que pase con un
     * diálogo o un menú delante no cuenta.
     */
    private var imeWanted = false
    private var restoring = false
    private val imeSampler = ViewTreeObserver.OnGlobalLayoutListener {
        if (hasWindowFocus() && !restoring) imeWanted = imeVisible()
    }

    private fun imeVisible() = ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(imeSampler)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(imeSampler)
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) return
        // Al cerrar un diálogo o un menú, el teclado vuelve como estaba: abierto si lo estaba
        // y cerrado si el usuario lo había ocultado para leer. Sin esto el sistema lo abría
        // al volver el foco, y un diálogo con su propio campo (renombrar, buscar) lo dejaba abierto.
        // Un momento después: justo al volver el foco, el teclado que deja un diálogo aún no
        // consta en los insets de esta ventana.
        restoring = true
        postDelayed({
            restoring = false
            val ime = imeVisible()
            if (imeWanted && !ime) showKeyboard()
            else if (!imeWanted && ime) ViewCompat.getWindowInsetsController(this)?.hide(WindowInsetsCompat.Type.ime())
        }, 300)
    }

    /**
     * Si se puede escribir. Con la sesión terminada no: se oculta el teclado y tocar la
     * terminal no lo vuelve a abrir (taparía media pantalla sin nada que escribir).
     */
    var acceptsInput = true
        set(value) {
            field = value
            if (!value) {
                imeWanted = false
                ViewCompat.getWindowInsetsController(this)?.hide(WindowInsetsCompat.Type.ime())
            }
        }

    fun showKeyboard() {
        if (!acceptsInput) return
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    // ───────────────────────────── Teclado ─────────────────────────────

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // Contraseña visible: el teclado no autocorrige ni retiene lo escrito en
        // una "composición": cada letra llega enseguida, que es lo que quiere una terminal.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // Y que no aprenda lo tecleado: aquí van contraseñas de sudo y órdenes con tokens.
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        composing = ""
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                replaceComposing(text.toString())
                composing = ""
                return true
            }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                // Algún teclado compone igualmente: lo compuesto ya está en la
                // terminal y cada cambio se manda como diferencia.
                replaceComposing(text.toString())
                composing = text.toString()
                return true
            }

            override fun finishComposingText(): Boolean {
                composing = ""
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(max(1, beforeLength)) { send(KeyEncoder.key(Key.BACKSPACE)) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event)
                return true
            }
        }
    }

    private fun send(bytes: ByteArray) = callbacks.onInput(bytes)

    /** Lo que el teclado está componiendo y ya se mandó. */
    private var composing = ""

    private fun replaceComposing(text: String) {
        val common = composing.commonPrefixWith(text).length
        repeat(composing.length - common) { send(KeyEncoder.key(Key.BACKSPACE)) }
        sendText(text.substring(common))
    }

    private fun sendText(text: String) {
        if (text.isEmpty()) return
        send(KeyEncoder.text(text, callbacks.takeMods()))
    }

    /** Una tecla especial (también desde la fila de teclas extra). */
    fun sendKey(k: Key, extra: Mods = Mods()) {
        val m = callbacks.takeMods()
        val mods = Mods(m.ctrl || extra.ctrl, m.alt || extra.alt, m.shift || extra.shift)
        send(KeyEncoder.key(k, mods, snapshot?.cursorKeysApp == true))
    }

    // Atrás no se intercepta: se devuelve al sistema (lo maneja el BackHandler de Compose).
    @SuppressLint("GestureBackNavigation")
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val mods = Mods(event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> Key.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
            KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
            KeyEvent.KEYCODE_MOVE_END -> Key.END
            KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
            KeyEvent.KEYCODE_INSERT -> Key.INSERT
            KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
            KeyEvent.KEYCODE_ESCAPE -> Key.ESC
            KeyEvent.KEYCODE_TAB -> Key.TAB
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
            KeyEvent.KEYCODE_DEL -> Key.BACKSPACE
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.entries[Key.F1.ordinal + keyCode - KeyEvent.KEYCODE_F1]
            KeyEvent.KEYCODE_BACK -> return super.onKeyDown(keyCode, event)
            else -> null
        }
        if (key != null) {
            sendKey(key, mods)
            return true
        }
        // Teclado físico: el carácter sin Ctrl/Alt, y los modificadores aparte.
        val ch = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (ch != 0) {
            val m = callbacks.takeMods()
            send(KeyEncoder.text(String(Character.toChars(ch)), Mods(mods.ctrl || m.ctrl, mods.alt || m.alt)))
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
