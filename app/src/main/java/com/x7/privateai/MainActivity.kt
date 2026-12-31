package com.x7.privateai

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.CalendarContract
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.text.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min
import kotlin.math.max

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private val es = Locale.forLanguageTag("es-ES")
private fun seconds(ms: Long) = String.format(es, "%.1f s", ms / 1000.0)

class MainActivity : Activity() {
    private val app get() = application as PrivateApp
    private val access by lazy { AppAccess(this) }
    private lateinit var bodyView: View
    private lateinit var gate: View
    private val dialogs = mutableSetOf<Dialog>()
    private var pendingShare: Intent? = null
    private var pendingResult: (() -> Unit)? = null
    private var active = false
    private lateinit var root: LinearLayout
    private lateinit var sidebar: LinearLayout
    private var wide = false
    private var hideSidebar = false
    private lateinit var panel: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var composer: LinearLayout
    private lateinit var input: EditText
    private lateinit var action: FrameLayout
    private lateinit var header: LinearLayout
    private lateinit var skillBar: LinearLayout
    private lateinit var attachmentBar: LinearLayout
    private lateinit var voiceBar: LinearLayout
    private lateinit var mic: View
    private lateinit var dictation: Dictation
    private var voiceChat = ""
    private var startDictationOnFocus = false
    private var starters: View? = null
    private var attachment: Attachment? = null
    private var reading = false
    private lateinit var footer: LinearLayout
    private var live: TextView? = null
    private var lastChat = ""
    private var lastCount = 0
    private var visibleStart = 0
    private var expandedReasoning = -1
    private var keyboardOpen = false
    private val barSize = 48
    private data class Draft(val chat: String, val text: String, val start: Int, val end: Int,
                             val attachment: Attachment?, val hideSidebar: Boolean)

    override fun onRetainNonConfigurationInstance(): Any =
        Draft(app.chat.id, input.text.toString(), input.selectionStart, input.selectionEnd, attachment, hideSidebar)

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun LinearLayout.put(view: View, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f,
                                 top: Int = 0, left: Int = 0, right: Int = 0, bottom: Int = 0,
                                 align: Int = -1) {
        addView(view, LinearLayout.LayoutParams(w, h, weight).apply {
            setMargins(dp(left), dp(top), dp(right), dp(bottom))
            gravity = align
        })
    }

    private fun label(value: CharSequence, size: Float, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = Typeface.create(resources.getFont(R.font.inter), if (bold) 600 else 400, false)
            includeFontPadding = false
            setLineSpacing(dp(2).toFloat(), 1f)
        }

    private fun glyph(symbol: Symbol, color: Int = ink, size: Int = 22) =
        Glyph(this, symbol, color, size)

    private fun icon(symbol: Symbol, name: String, color: Int = ink, size: Int = 22, click: () -> Unit) =
        glyph(symbol, color, size).apply {
            contentDescription = name
            isFocusable = true
            background = press(radius = 24)
            setOnClickListener { click() }
        }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        root = object : LinearLayout(this@MainActivity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = context.dp(if (app.ready) 720 else 560)
                val side = max(0, (MeasureSpec.getSize(widthMeasureSpec) - limit) / 2)
                if (paddingLeft != side) setPadding(side, 0, side, 0)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
        }
        header = row().apply { setPadding(dp(8), dp(4), dp(8), dp(4)) }
        content = column()
        panel = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        composer = row().apply {
            background = shape(Color.WHITE, 28, border)
            elevation = dp(3).toFloat()
            outlineAmbientShadowColor = Color.rgb(80, 85, 95)
            outlineSpotShadowColor = Color.rgb(80, 85, 95)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            gravity = Gravity.BOTTOM
        }
        input = EditText(this).apply {
            isSaveEnabled = false
            hint = "Pregunta lo que quieras"
            setTextColor(ink)
            setHintTextColor(muted)
            textSize = 16f
            minHeight = dp(48)
            maxLines = 5
            background = null
            setPadding(dp(3), dp(10), dp(4), dp(10))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(8000))
            setOnKeyListener { _, code, event ->
                if (code == KeyEvent.KEYCODE_ENTER && !event.isShiftPressed &&
                    event.action == KeyEvent.ACTION_DOWN && !app.replying) {
                    send()
                    true
                } else false
            }
        }
        action = FrameLayout(this).apply {
            isFocusable = true
            setOnClickListener {
                when (tag) {
                    Symbol.Stop -> app.stop()
                    Symbol.Mic -> dictate()
                    else -> send()
                }
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(text: Editable?) = updateButton()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        composer.put(icon(Symbol.Plus, "Adjuntar", size = 25) { attachMenu() }, dp(48), dp(48))
        composer.put(input, 0, WRAP, 1f)
        mic = icon(Symbol.Mic, "Dictar sin conexión", size = 21) { dictate() }
        composer.put(mic, dp(48), dp(48))
        composer.put(action, dp(48), dp(48))
        dictation = Dictation(this, ::updateVoice) { value, error ->
            if (voiceChat == app.chat.id && !isDestroyed && !isFinishing) {
                if (error != null) notice(error)
                else if (value != null) {
                    if (input.length() + value.length + 1 <= 8000) {
                        if (input.length() > 0 && !input.text.last().isWhitespace()) input.append(" ")
                        input.append(value)
                        input.setSelection(input.length())
                    } else notice("No cabe el dictado. Acorta el mensaje e inténtalo de nuevo.")
                }
            }
        }
        skillBar = row().apply { setPadding(dp(18), dp(2), dp(18), dp(2)) }
        footer = row().apply { gravity = Gravity.CENTER }
        root.put(header)
        root.put(panel, MATCH, 0, 1f)
        root.put(skillBar)
        attachmentBar = row().apply { setPadding(dp(12), dp(2), dp(5), dp(2)); background = shape(surface, 12, border) }
        root.put(attachmentBar, top = 4, left = 16, right = 16)
        voiceBar = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)); background = shape(surface, 28, border) }
        root.put(voiceBar, top = 4, left = 16, right = 16)
        root.put(composer, top = 8, left = 14, right = 14)
        root.put(footer, top = 10, left = 12, right = 12, bottom = 12)
        val windowRow = row().apply {
            setBackgroundColor(Color.WHITE)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
        }
        sidebar = column().apply {
            setBackgroundColor(surface)
            visibility = View.GONE
            setPadding(dp(12), dp(6), dp(12), dp(8))
        }
        windowRow.put(sidebar, dp(260), MATCH)
        windowRow.put(root, 0, MATCH, 1f)
        windowRow.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val expanded = view.width - view.paddingLeft - view.paddingRight >= dp(760) &&
                resources.configuration.screenHeightDp >= 480
            if (wide != expanded) {
                wide = expanded
                view.post {
                    updateSidebar()
                    updateHeader()
                }
            }
        }
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val lines = if (view.height < dp(320)) 2 else 5
            val hint = composerHint()
            val headerState = if (keyboardOpen && view.height < dp(210)) View.GONE else View.VISIBLE
            if (input.maxLines != lines || input.hint != hint || header.visibility != headerState) {
                view.post {
                    input.maxLines = lines
                    input.hint = hint
                    header.visibility = headerState
                }
            }
        }
        bodyView = windowRow
        gate = column().apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            put(glyph(Symbol.Lock, ink, 32), dp(44), dp(44))
            put(label("X7 está bloqueada", 23f, ink, true), WRAP, top = 14)
            put(button("Desbloquear X7") {
                access.authenticate(null) { error ->
                    if (error == null) reveal() else notice(error)
                }
            }, dp(228), top = 24)
        }
        protectWindows()
        bodyView.visibility = if (access.locked) View.GONE else View.VISIBLE
        gate.visibility = if (access.locked) View.VISIBLE else View.GONE
        setContentView(FrameLayout(this).apply {
            addView(bodyView)
            addView(gate)
        })
        if (Build.VERSION.SDK_INT >= 30) windowRow.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val wasOpen = keyboardOpen
            keyboardOpen = ime.bottom > bars.bottom
            windowRow.setPadding(bars.left, bars.top, bars.right,
                max(bars.bottom, ime.bottom) + if (keyboardOpen || !app.ready) dp(8) else 0)
            footer.visibility = if (keyboardOpen || !app.ready) View.GONE else View.VISIBLE
            if (keyboardOpen != wasOpen) {
                if (app.chat.turns.isNotEmpty()) toEnd()
                else if (app.ready) panel.post { render() }
            }
            insets
        }
        val saved = lastNonConfigurationInstance as? Draft
        if (saved != null && saved.chat == app.chat.id) {
            lastChat = saved.chat
            visibleStart = max(0, app.chat.turns.size - 20)
            input.setText(saved.text)
            input.setSelection(saved.start.coerceIn(0, input.length()), saved.end.coerceIn(0, input.length()))
            attachment = saved.attachment
            hideSidebar = saved.hideSidebar
        } else if (state == null) receiveShared(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!app.ready || app.chat.turns.isEmpty()) render()
    }

    override fun onStart() {
        super.onStart()
        active = true
        if (!access.locked) reveal()
    }

    private fun protectWindows() {
        (dialogs.mapNotNull { it.window } + window).forEach {
            if (access.enabled) it.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else it.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun reveal() {
        if (!active || access.locked) return
        app.start()
        gate.visibility = View.GONE
        bodyView.visibility = View.VISIBLE
        app.foreground(true)
        app.focus(hasWindowFocus())
        app.onChange = { partial -> if (partial) updateLive() else render() }
        render()
        pendingShare?.let { pendingShare = null; receiveShared(it) }
        pendingResult?.let { pendingResult = null; it() }
    }

    override fun onPause() {
        startDictationOnFocus = false
        dictation.cancel()
        super.onPause()
    }

    override fun onStop() {
        app.onChange = null
        app.onDownload = null
        active = false
        access.close()
        if (!isChangingConfigurations) {
            app.foreground(false)
            if (app.chat.temporary) {
                app.clearTemporary()
                input.text.clear()
                attachment = null
                content.removeAllViews()
                live = null
            }
        }
        dialogs.toList().forEach { it.dismiss() }
        if (access.locked) {
            hideKeyboard()
            bodyView.visibility = View.GONE
            gate.visibility = View.VISIBLE
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        app.focus(hasFocus && !access.locked)
        if (hasFocus && !access.locked && startDictationOnFocus) {
            startDictationOnFocus = false
            if (voiceChat == app.chat.id && app.ready && !app.replying && !reading) dictation.start()
        }
    }

    private fun send() {
        val item = attachment
        val text = input.text.toString().trim().ifBlank { item?.question.orEmpty() }
        if (dictation.busy || reading || text.isBlank() || !app.ready || app.replying) return
        val request = text.lowercase(Locale.ROOT).replace(Regex("[¿?¡!,.:]"), "").removePrefix("x7 ").trim()
        when (request) {
            "hay algo sospechoso en mi móvil", "hay algo sospechoso en mi movil", "cómo puedo mejorar mi privacidad",
            "como puedo mejorar mi privacidad", "revisar mi privacidad" -> { privacy(); return }
            "creo que me han hackeado", "me han hackeado" -> { incidents(); return }
            "este correo es una estafa", "este mensaje es una estafa", "analizar una posible estafa" -> {
                if (item != null) analyze(item) else shieldInput(false)
                return
            }
            "comprobar un enlace" -> { shieldInput(true); return }
            "shield", "abrir shield" -> { shieldHome(); return }
        }
        attachment = null
        input.text.clear()
        hideKeyboard()
        app.ask(text, attachment = item)
    }

    private fun hideKeyboard() {
        input.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun showKeyboard() {
        input.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(input, 0)
    }

    private fun composerHint() = when {
        attachment != null -> attachment?.question.orEmpty()
        root.width < dp(342) || resources.configuration.fontScale > 1.15f -> "Mensaje"
        else -> "Pregunta lo que quieras"
    }

    private fun updateButton() {
        starters?.visibility = if (attachment == null && !dictation.busy && !reading) View.VISIBLE else View.GONE
        val style = when {
            app.replying -> Symbol.Stop
            attachment != null || !input.text.isNullOrBlank() -> Symbol.Send
            else -> Symbol.Mic
        }
        mic.visibility = if (style == Symbol.Send) View.VISIBLE else View.GONE
        mic.isEnabled = !reading && !dictation.busy
        action.isEnabled = if (app.replying) !app.stopping else app.ready && !reading && !dictation.busy
        action.alpha = if (action.isEnabled) 1f else .45f
        if (action.tag == style) return
        action.tag = style
        action.contentDescription = when (style) {
            Symbol.Stop -> "Detener respuesta"
            Symbol.Mic -> "Dictar sin conexión"
            else -> "Enviar mensaje"
        }
        action.removeAllViews()
        action.addView(glyph(style, Color.WHITE, if (style == Symbol.Mic) 21 else 23), FrameLayout.LayoutParams(MATCH, MATCH))
        action.background = InsetDrawable(press(ink, 20), dp(4))
    }

    private fun render() {
        if (!active || access.locked) return
        app.onDownload = null
        val changed = lastChat != app.chat.id || app.chat.turns.size != lastCount
        if (lastChat != app.chat.id) {
            dictation.cancel()
            if (lastChat.isNotEmpty()) attachment = null
            input.text.clear()
            lastChat = app.chat.id
            visibleStart = max(0, app.chat.turns.size - 20)
            expandedReasoning = -1
        }
        lastCount = app.chat.turns.size
        val follow = changed || nearEnd()
        starters = null
        updateSidebar()
        updateHeader()
        updateSkillBar()
        updateAttachment()
        updateVoice()
        footer.removeAllViews()
        val empty = app.chat.turns.isEmpty()
        if (empty) footer.put(glyph(Symbol.Lock, muted, 13), dp(14), dp(16), right = 4)
        footer.put(label(if (app.chat.temporary) "Sin historial · Se borra al salir de X7 o cambiar de chat" else if (empty) "Tus chats se quedan en este dispositivo" else "La IA puede equivocarse. Comprueba los datos.",
            11.5f, muted).apply { gravity = Gravity.CENTER }, WRAP)
        footer.visibility = if (app.ready && !keyboardOpen) View.VISIBLE else View.GONE
        updateButton()
        root.keepScreenOn = app.replying || app.preparing || dictation.recording
        content.removeAllViews()
        live = null
        when {
            !app.ready -> welcome(false)
            app.chat.turns.isEmpty() -> welcome(true)
            else -> messages()
        }
        root.requestApplyInsets()
        if (app.chat.turns.isEmpty()) panel.scrollTo(0, 0) else if (follow) toEnd()
    }

    private fun updateSkillBar() {
        skillBar.removeAllViews()
        val skill = app.activeSkill
        skillBar.visibility = if (skill != null && app.ready) View.VISIBLE else View.GONE
        if (skill == null) return
        val chip = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = press(surface, 14, border)
            isFocusable = true
            setPadding(dp(11), dp(5), dp(7), dp(5))
            put(glyph(skill.symbol, actionBlue, 14), dp(15), dp(15))
            put(label(skill.name, 12.5f, actionBlue, true), WRAP, left = 7)
            put(icon(Symbol.Close, "Quitar habilidad", muted, 14) { app.setSkill(null) }, dp(30), dp(30), left = 6)
            setOnClickListener { skills() }
        }
        skillBar.put(chip, WRAP, WRAP)
    }

    private fun updateHeader() {
        header.removeAllViews()
        val left = icon(Symbol.History, if (sidebar.visibility == View.VISIBLE) "Ocultar historial" else "Historial de chats") {
            if (dictation.busy || reading) return@icon
            if (wide && app.ready) {
                hideSidebar = !hideSidebar
                updateSidebar()
                updateHeader()
            } else history()
        }
        val right = icon(Symbol.New, "Nuevo chat") { hideKeyboard(); app.select() }
        left.isEnabled = !app.replying
        right.isEnabled = app.ready && left.isEnabled
        if (!app.ready) right.visibility = View.INVISIBLE
        else if (app.replying) { left.alpha = .44f; right.alpha = .44f }
        header.put(left, dp(barSize), dp(barSize))
        val center = row().apply {
            gravity = Gravity.CENTER
            isFocusable = true
            background = press(radius = 22)
            setOnClickListener { settings() }
            setPadding(dp(6), 0, dp(6), 0)
            put(label(if (app.chat.temporary) "Chat temporal" else "X7 Private AI", 17f, ink, true).apply {
                letterSpacing = -.025f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, WRAP)
            put(glyph(Symbol.Down, muted, 15), dp(16), dp(16), left = 4)
        }
        header.put(center, 0, dp(barSize), 1f)
        header.put(right, dp(barSize), dp(barSize))
    }

    private fun trialNotice() = column().apply {
        background = shape(surface, 16)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        put(label(getString(R.string.trial_title), 16f, ink, true).apply { isAccessibilityHeading = true })
        put(label(getString(R.string.trial_details), 14f, muted), top = 6)
        put(label(getString(R.string.trial_responsibility), 14f, muted), top = 6)
        put(label(getString(R.string.trademark), 12f, muted), top = 10)
        val email = getString(R.string.contact_email)
        put(label(email, 14f, actionBlue).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            contentDescription = "Contacto general por correo, $email"
            isFocusable = true
            setOnClickListener {
                try { startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null))) }
                catch (_: ActivityNotFoundException) { notice("No hay ninguna app de correo configurada.") }
            }
        }, WRAP)
    }

    private fun welcome(ready: Boolean) {
        val compact = keyboardOpen || resources.configuration.screenHeightDp < 490
        content.setPadding(dp(12), dp(8), dp(12), dp(10))
        val intro = column().apply { gravity = Gravity.CENTER }
        val download = app.download
        val transfer = download?.takeIf { app.percent < 100 }
        val title = when {
            ready -> "¿En qué te ayudo?"
            download?.request == ModelAsset.PHOTOS -> "Activando fotos"
            transfer?.asset == ModelAsset.PHOTOS -> "1 de 2 · Visión"
            transfer != null -> "2 de 2 · Chat"
            download != null -> "Instalando el modelo"
            app.calibrating -> "Ajustando el motor"
            app.preparing -> "Preparando el chat"
            app.hasModel -> "No se pudo iniciar"
            else -> "Tu IA sin conexión"
        }
        if (!keyboardOpen || !ready) intro.put(ImageView(this).apply {
            setImageResource(R.drawable.mark)
            setColorFilter(actionBlue)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, dp(if (compact) 90 else 118), dp(if (compact) 20 else 26))
        intro.put(label(title, if (compact) 23f else 28f, ink, true).apply {
            letterSpacing = -.035f
            gravity = Gravity.CENTER
        }, top = if (compact) 12 else 18)
        if (ready && !keyboardOpen) {
            val choices = LinearLayout(this).apply {
                val config = resources.configuration
                if (config.screenWidthDp < 344 || config.fontScale > 1.12f) orientation = LinearLayout.VERTICAL
                visibility = if (attachment == null && !dictation.busy && !reading) View.VISIBLE else View.GONE
                gravity = Gravity.CENTER
                starter(Symbol.Feather, actionBlue, "Redactar", "Ayúdame a redactar un correo sobre ")
                starter(Symbol.Text, teal, "Resumir", "Resume los puntos clave de este texto.\n\n")
                starter(Symbol.Idea, amber, "Ideas", "Dame tres ideas para ")
            }
            starters = choices
            intro.put(choices, WRAP, top = if (compact) 10 else 22)
        } else if (!ready) {
            intro.put(label(app.progress, 15f, muted).apply {
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setLineSpacing(dp(4).toFloat(), 1f)
            }, top = 14, left = 14, right = 14)
            intro.put(button("Usar X7 Shield sin descargar Qwen", false) { shieldHome() }.apply {
                setTextColor(actionBlue)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                minHeight = dp(46)
            }, WRAP, top = if (compact) 6 else 16)
        }
        if (!ready && app.preparing) {
            val meter = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = transfer == null
                val tint = android.content.res.ColorStateList.valueOf(actionBlue)
                progressTintList = tint
                indeterminateTintList = tint
                contentDescription = title
            }
            if (transfer != null) {
                val status = label("", 15f, ink, true).apply { gravity = Gravity.CENTER }
                intro.put(status, top = 22)
                app.onDownload = { value ->
                    meter.progress = value
                    status.text = getString(R.string.download_progress, value, transfer.request.downloadLabel)
                }
                app.onDownload?.invoke(app.percent)
            }
            intro.put(meter, MATCH, dp(12), top = if (transfer != null) 8 else 18, left = 16, right = 16)
        }
        content.put(intro, MATCH, WRAP, 1f, bottom = if (compact) 6 else 18)
        if (ready) return
        if (transfer != null) {
            content.put(button("Pausar descarga", false) {
                transfer.paused = true
                render()
            }.apply {
                if (transfer.paused) {
                    setText(R.string.pausing)
                    isEnabled = false
                }
            })
        } else if (app.calibrating) {
            content.put(label("X7 compara los procesadores con texto de ejemplo. Puede tardar unos minutos. Si prefieres empezar ya, puedes repetir la prueba desde Modelo local.", 14f, muted).apply {
                gravity = Gravity.CENTER
            }, bottom = 16)
            content.put(button("Abrir el chat ahora", false) { app.cancelTest() })
        } else if (!app.preparing && app.hasModel) {
            content.put(button("Volver a intentar") { app.importModel() })
        } else if (!app.preparing) {
            val model = ModelAsset.CHAT
            content.put(trialNotice(), bottom = 16)
            content.put(label("Descarga desde Hugging Face sin registrarte. Necesitas Wi-Fi y 4 GB libres. Whisper ya viene incluido.", 14f, muted).apply {
                gravity = Gravity.CENTER
            }, bottom = 15)
            content.put(button(downloadTitle(model)) { app.downloadModel(model) })
            content.put(button("Ya tengo el archivo", false) { chooseModel() }, top = 8)
            if (ModelAsset.entries.any { it.partial(noBackupFilesDir).exists() }) content.put(button("Borrar descarga parcial", false) {
                discardDownload(model)
            })
        }
    }

    private fun downloadTitle(asset: ModelAsset): String {
        val remaining = asset.remaining(noBackupFilesDir)
        if (remaining == 0L) return "Verificar descarga"
        if (remaining < asset.downloadSize) return "Reanudar · ${(remaining + 999_999) / 1_000_000} MB restantes"
        return (if (asset == ModelAsset.CHAT) "Descargar" else "Activar fotos") + " · ${asset.downloadLabel}"
    }

    private fun discardDownload(asset: ModelAsset) {
        if (app.download != null) return
        val assets = if (asset == ModelAsset.CHAT) ModelAsset.entries else listOf(asset)
        if (assets.map { it.partial(noBackupFilesDir) }.any { it.exists() && !it.delete() }) notice("No se pudo borrar la descarga.")
        else if (asset == ModelAsset.CHAT) app.importModel()
        else notice("Descarga parcial eliminada.")
    }

    private fun LinearLayout.starter(symbol: Symbol, color: Int, title: String, example: String) {
        val card = row().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            background = InsetDrawable(press(Color.WHITE, 20, border), 0, dp(4), 0, dp(4))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isFocusable = true
            put(glyph(symbol, color, 17), dp(17), dp(18))
            put(label(title, 13f, ink), WRAP, left = 6)
            setOnClickListener {
                if (input.text.isNotBlank()) {
                    AlertDialog.Builder(this@MainActivity).setTitle("¿Sustituir el borrador?")
                        .setMessage("El ejemplo reemplazará el texto que has escrito.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Sustituir") { _, _ -> fill(example) }.show().also { trackAlert(it) }
                } else fill(example)
            }
        }
        put(card, WRAP, left = 4, right = 4)
    }

    private fun fill(value: String) {
        input.setText(value)
        input.setSelection(value.length)
        showKeyboard()
    }

    private fun messages() {
        content.setPadding(dp(18), dp(14), dp(18), dp(6))
        if (visibleStart > 0) content.put(button("Cargar mensajes anteriores", false) {
            val oldHeight = content.height
            val oldY = panel.scrollY
            visibleStart = max(0, visibleStart - 20)
            render()
            panel.post { panel.scrollTo(0, oldY + content.height - oldHeight) }
        })
        val turns = app.chat.turns
        for (i in visibleStart until turns.size) {
            val turn = turns[i]
            val generating = i == turns.lastIndex && app.replying
            val query = column().apply {
                background = shape(raised, 21)
                setPadding(dp(15), dp(12), dp(15), dp(12))
                if (turn.source.isNotBlank()) put(label(turn.source, 13f, actionBlue).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }, WRAP, bottom = 5)
                put(label(turn.query, 16f).apply { setLineSpacing(dp(4).toFloat(), 1f) }, WRAP)
                setOnLongClickListener { messageActions(i); true }
            }
            content.put(query, WRAP, WRAP, top = if (i == visibleStart) 3 else 24,
                left = 22, align = Gravity.END)
            content.put(Space(this), MATCH, dp(18))
            if (generating) {
                val stream = row().apply { gravity = Gravity.TOP }
                stream.put(ResponseIndicator(this), dp(24), dp(24), right = 8)
                val answer = label("", 16f).apply {
                    setLineSpacing(dp(5).toFloat(), 1f)
                    setTextIsSelectable(false)
                }
                stream.put(answer, 0, WRAP, 1f)
                content.put(stream)
                live = answer
                updateLive()
            } else {
                finished(i, turn)
            }
        }
    }

    private fun finished(index: Int, turn: Turn) {
        val (thinking, visible) = Reasoning.split(turn.answer)
        if (thinking.isNotEmpty()) content.put(reasoningBlock(index, thinking), top = 2, bottom = 4)
        if (visible.isNotBlank()) {
            val body = column()
            Markdown.render(this, visible, body)
            content.put(body, top = 1)
        } else {
            val fallback = label(when (turn.status) {
                "Error" -> "No se pudo completar la respuesta. Vuelve a intentarlo."
                "Detenida" -> "Respuesta detenida."
                "Interrumpida" -> "Se interrumpió la respuesta."
                else -> turn.status
            }, 16f, if (turn.status == "Error") danger else muted).apply {
                setLineSpacing(dp(5).toFloat(), 1f)
            }
            content.put(fallback, top = 1)
        }
        val meta = row()
        if (turn.answer.isNotBlank() && turn.status.isNotEmpty()) content.put(label(turn.status, 13f, muted), top = 8)
        if (visible.isNotBlank() && turn.status.isEmpty()) meta.put(icon(Symbol.Copy, "Copiar respuesta", muted, 17) {
            copy(visible)
        }, dp(48), dp(48))
        if (visible.isNotBlank()) meta.put(icon(Symbol.Share, "Usar en otra app", muted, 19) {
            exportAnswer(visible)
        }, dp(48), dp(48))
        if (turn.source.isEmpty() && index == app.chat.turns.lastIndex && !app.replying) meta.put(icon(Symbol.Refresh, "Regenerar respuesta", muted, 18) {
            if (!dictation.busy) app.ask(turn.query, true)
        }, dp(48), dp(48))
        if (turn.count > 0) meta.put(icon(Symbol.Info, "Rendimiento de la respuesta", muted, 17) {
            metrics(turn)
        }, dp(48), dp(48))
        if (meta.childCount > 0) content.put(meta, top = 2, left = -12)
        if (turn.contextTrimmed) content.put(label("Se usaron los mensajes más recientes para ajustar el contexto.", 12f, muted))
        if (index == app.chat.turns.lastIndex && !app.replying && turn.status.isEmpty()) {
            val ideas = app.followUps(visible)
            if (ideas.isNotEmpty()) content.put(followUpRow(ideas), top = 2, bottom = 8)
        }
    }

    private fun reasoningBlock(index: Int, thinking: String): View {
        val expanded = expandedReasoning == index
        val box = column()
        val chip = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            background = press(surface, 9, border)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            put(glyph(Symbol.Spark, actionBlue, 15), dp(16), dp(16))
            put(label(if (expanded) "Ocultar razonamiento" else "Razonamiento", 12.5f, muted, true), WRAP, left = 7)
            val arrow = glyph(Symbol.Down, muted, 14)
            if (expanded) arrow.rotation = 180f
            put(arrow, dp(15), dp(15), left = 5)
            setOnClickListener {
                expandedReasoning = if (expanded) -1 else index
                render()
            }
        }
        box.put(chip, WRAP, WRAP)
        if (expanded) {
            box.put(label(thinking, 13.5f, muted).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(dp(12), dp(8), dp(4), dp(2))
            }, top = 2)
        }
        return box
    }

    private fun followUpRow(ideas: List<String>): View {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val strip = row().apply { gravity = Gravity.CENTER_VERTICAL }
        for (idea in ideas) {
            val chip = label(idea, 13f, ink).apply {
                background = InsetDrawable(press(Color.WHITE, 20, border), 0, dp(4), 0, dp(4))
                setPadding(dp(13), dp(8), dp(13), dp(8))
                minHeight = dp(48)
                gravity = Gravity.CENTER
                isFocusable = true
                setOnClickListener { if (!app.replying && app.ready && !dictation.busy && !reading) app.ask(idea) }
            }
            strip.put(chip, WRAP, WRAP, right = 8)
        }
        scroll.addView(strip, FrameLayout.LayoutParams(WRAP, WRAP))
        return scroll
    }

    private fun nearEnd() = content.height - panel.height - panel.scrollY < dp(85)
    private fun toEnd() { panel.post { panel.scrollTo(0, max(0, content.height - panel.height)) } }

    private fun updateLive() {
        val turn = app.chat.turns.lastOrNull() ?: return
        val follow = nearEnd()
        val (thinking, visible) = Reasoning.split(turn.answer)
        live?.text = when {
            visible.isNotEmpty() -> Markdown.inline(visible)
            thinking.isNotEmpty() -> "Razonando…"
            else -> if (app.stopping) "Deteniendo…" else "Leyendo tu mensaje…"
        }
        if (app.stopping) updateButton()
        if (follow) toEnd()
    }

    private fun messageActions(index: Int) {
        val turn = app.chat.turns.getOrNull(index) ?: return
        if (app.replying) return
        sheet("Tu mensaje") { dialog ->
            put(button("Copiar") { dialog.dismiss(); copy(turn.query) }, bottom = 8)
            if (turn.source.isNotEmpty()) {
                put(label("Para volver a analizar el adjunto, vuelve a seleccionarlo con el botón +.", 13f, muted))
                return@sheet
            }
            put(button("Editar y reenviar", false) {
                dialog.dismiss()
                app.editAt(index)?.let { query ->
                    input.setText(query)
                    input.setSelection(query.length)
                    showKeyboard()
                }
            }, bottom = 8)
            put(label("Al editar, se descartan las respuestas posteriores a este mensaje.", 12.5f, muted), top = 4)
        }
    }

    private fun copy(value: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("X7 Private AI", value))
        Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show()
    }

    private fun button(title: String, primary: Boolean = true, fn: () -> Unit) =
        label(title, 15f, if (primary) Color.WHITE else ink, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            minHeight = dp(50)
            background = press(if (primary) ink else raised, 25)
            isFocusable = true
            setOnClickListener { fn() }
        }

    private fun trackAlert(dialog: Dialog) {
        dialogs.add(dialog)
        if (access.enabled) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { dialogs.remove(dialog) }
    }

    private fun sheet(title: String, onClose: () -> Unit = {}, body: LinearLayout.(Dialog) -> Unit) {
        if (!active || access.locked || isFinishing || isDestroyed) return
        hideKeyboard()
        val dialog = Dialog(this)
        dialogs.add(dialog)
        if (access.enabled) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val layout = column().apply {
            background = shape(Color.WHITE, 26)
            setPadding(dp(20), dp(14), dp(20), dp(21))
        }
        val heading = row().apply {
            put(label(title, 21f, ink, true), 0, WRAP, 1f)
            put(icon(Symbol.Close, "Cerrar", muted) { dialog.dismiss() }, dp(48), dp(48))
        }
        layout.put(heading, bottom = 8)
        layout.body(dialog)
        dialog.setContentView(ScrollView(this).apply { addView(layout) })
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            setDimAmount(.24f)
        }
        dialog.show()
        val resize = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            dialog.window?.setLayout(min(root.width - dp(28), dp(460)), WRAP)
        }
        root.addOnLayoutChangeListener(resize)
        dialog.setOnDismissListener { dialogs.remove(dialog); root.removeOnLayoutChangeListener(resize); onClose() }
        dialog.window?.setLayout(min(root.width - dp(28), dp(460)), WRAP)
    }


    private val shield by lazy { Shield(assets.open("shield.json").bufferedReader().use { it.readText() }) }
    private val protection by lazy { getSharedPreferences("shield", MODE_PRIVATE) }

    private fun LinearLayout.menuLink(icon: Symbol, title: String, select: () -> Unit) {
        put(row().apply {
            isFocusable = true
            background = press(radius = 14)
            setPadding(dp(9), dp(6), dp(8), dp(6))
            put(glyph(icon, if (icon == Symbol.Shield) actionBlue else ink, 21), dp(24), dp(36))
            put(label(title, 15f, ink, true), 0, WRAP, 1f, left = 12)
            setOnClickListener { select() }
        })
    }

    private fun LinearLayout.navigation(dialog: Dialog?) {
        if (app.ready) menuLink(Symbol.Lock, if (app.chat.temporary) "Cerrar chat temporal" else "Chat temporal") {
            if (app.replying || dictation.busy || reading) notice("Espera a que termine la operación actual.")
            else {
                dialog?.dismiss()
                hideKeyboard()
                app.select(Chat(temporary = !app.chat.temporary))
            }
        }
        menuLink(Symbol.Shield, "X7 Shield") { dialog?.dismiss(); shieldHome() }
        menuLink(Symbol.Lock, "Privacidad") { dialog?.dismiss(); privacy() }
        menuLink(Symbol.Model, "Modelos") { dialog?.dismiss(); settings(true) }
        menuLink(Symbol.Gear, "Configuración") { dialog?.dismiss(); settings() }
        put(View(this@MainActivity).apply { setBackgroundColor(border) }, MATCH, dp(1), top = 9, bottom = 10)
    }

    private fun shieldHome() = sheet("X7 Shield") { dialog ->
        put(label("Revisa lo que te envían sin abrir enlaces. El análisis se queda en el dispositivo y fuera del historial.", 14f, muted), bottom = 12)
        menuLink(Symbol.Text, "Analizar una posible estafa") { dialog.dismiss(); shieldInput(false) }
        menuLink(Symbol.Arrow, "Comprobar un enlace") { dialog.dismiss(); shieldInput(true) }
        menuLink(Symbol.Photo, "Captura, QR o documento") { pickShieldFile(dialog, false) }
        menuLink(Symbol.Mic, "Analizar una nota de voz") { pickShieldFile(dialog, true) }
        put(label("Hasta 16 MB. Whisper transcribe los primeros 2 minutos sin usar el micrófono.", 13f, muted), bottom = 8)
        attachment?.let { existing ->
            menuLink(Symbol.Shield, "Revisar el adjunto del chat") { dialog.dismiss(); analyze(existing) }
        }
        menuLink(Symbol.Lock, "Revisar mi privacidad") { dialog.dismiss(); privacy() }
        menuLink(Symbol.Info, "Creo que me han hackeado") { dialog.dismiss(); incidents() }
        put(label("Compartir con X7", 16f, ink, true), top = 18)
        put(Switch(this@MainActivity).apply {
            setText(R.string.shield_shared)
            setTextColor(ink)
            textSize = 14f
            minHeight = dp(50)
            isChecked = protection.getBoolean("reviewShared", false)
            setOnCheckedChangeListener { _, active -> protection.edit().putBoolean("reviewShared", active).apply() }
        })
        put(label("Elige «X7 Shield» al compartir desde otra app. Hasta que prepares el chat, todo lo que compartas con X7 se abre en Shield.", 13f, muted))
    }

    private fun pickShieldFile(dialog: Dialog, audio: Boolean) {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, if (audio) arrayOf("audio/*", "application/ogg")
                else arrayOf("image/*", "text/*", "application/pdf", "application/json"))
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        try { startActivityForResult(picker, if (audio) 208 else 207); dialog.dismiss() }
        catch (_: ActivityNotFoundException) { notice("No se pudo abrir el selector de archivos.") }
    }

    private fun shieldInput(link: Boolean, draft: String = "") = sheet(if (link) "Comprobar enlace" else "Analizar mensaje") { dialog ->
        put(label("Omite contraseñas, códigos y números de cuenta. No se consultará ninguna web.", 14f, muted))
        val data = editField(if (link) "https://ejemplo.com" else "Pega el mensaje sospechoso", draft, if (link) 2 else 5)
        data.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        data.isSaveEnabled = false
        data.gravity = Gravity.TOP
        data.inputType = data.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES.inv()
        put(data, top = 16)
        put(button("Analizar en el dispositivo") {
            val text = data.text.toString().trim()
            if (text.isBlank() || text.length > 12000) {
                data.error = "Escribe entre 1 y 12 000 caracteres."
            } else {
                dialog.dismiss()
                analyze(Attachment("Texto", text), link)
            }
        }, top = 14)
    }

    private fun shieldFile(uri: Uri, audio: Boolean = false) {
        if (uri.scheme != "content" || reading || dictation.busy) return
        reading = true
        updateButton()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        sheet("X7 Shield", onClose = { cancelled.set(true) }) { dialog ->
            put(ProgressBar(this@MainActivity), MATCH, dp(36))
            put(label(if (audio) "Transcribiendo con Whisper en el dispositivo…" else "Leyendo el archivo en el dispositivo…",
                15f, muted).apply { gravity = Gravity.CENTER }, top = 14)
            put(button("Cancelar", false) { dialog.dismiss() }, top = 16)
            Thread {
                val item = runCatching {
                    Attachment.read(applicationContext, uri) { bytes -> dictation.readNote(bytes) { cancelled.get() } }
                }.getOrNull()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    reading = false
                    updateAttachment()
                    updateButton()
                    if (!dialog.isShowing || cancelled.get()) return@runOnUiThread
                    dialog.dismiss()
                    if (item != null) analyze(item)
                    else notice(if (audio) "No se pudo transcribir. Elige un audio local con voz de hasta 16 MB."
                        else "Elige una imagen, PDF o texto local de hasta 16 MB.")
                }
            }.start()
        }
    }

    private fun analyze(item: Attachment, link: Boolean = false) {
        sheet("X7 Shield", onClose = { app.cancelShield() }) { dialog ->
            val area = column()
            put(area)
            area.put(label(if (item.photo != null) "Leyendo texto y códigos QR en el dispositivo…"
                else "Analizando en el dispositivo…", 14f, muted))
            Thread {
                val review = runCatching {
                    val scan = item.photo?.let { readShieldImage(applicationContext, it) }
                    val text = if (scan != null) (scan.codes + scan.text).joinToString("\n").trim() else item.text
                    (if (text.isNotBlank()) shield.analyze(text.take(12000), link) else null) to
                        scan?.copy(partial = scan.partial || text.length > 12000)
                }
                runOnUiThread {
                    if (!dialog.isShowing || isDestroyed) return@runOnUiThread
                    area.removeAllViews()
                    val report = review.getOrNull()?.first
                    val scan = review.getOrNull()?.second
                    val codes = scan?.codes?.size ?: 0
                    val extracted = if (item.transcript) item.text else scan?.text.orEmpty()
                    if (item.partial || scan?.partial == true) {
                        area.put(label(if (item.transcript) "Transcripción parcial · hasta 2 minutos, puede faltar voz"
                            else "Lectura parcial · solo la parte disponible", 13f, amber, true), bottom = 10)
                    }
                    if (codes > 0) area.put(label("Códigos QR leídos · $codes", 13f, actionBlue, true), bottom = 8)
                    if (extracted.isNotBlank()) {
                        val origin = if (item.transcript) "Whisper · Nota de voz" else "Texto de la imagen"
                        area.put(label(origin, 13f, actionBlue, true), bottom = 8)
                    }
                    if (report != null) {
                        val tone = when { report.high -> danger; report.reasons.isEmpty() -> ink; else -> amber }
                        area.put(label(report.title, 21f, tone, true))
                        if (report.domains.isNotEmpty()) {
                            area.put(label("Dominios visibles", 13f, muted), top = 14)
                            area.put(label(report.domains.joinToString("\n"), 15f, ink, true), top = 4)
                        }
                        for (reason in report.reasons) area.put(label("•  $reason", 14f), top = 10)
                        area.put(label(report.advice, 15f, ink, true), top = 16)
                        area.put(label("Reglas locales de texto y enlaces. No se han abierto enlaces ni comprobado su reputación.", 13f, muted), top = 8)
                    } else area.put(label(if (review.isFailure) "Análisis incompleto. Prueba con otro archivo."
                        else "No se ha podido leer texto ni un QR. Prueba con una captura más nítida.", 15f))
                    if (extracted.isNotBlank()) {
                        area.put(label(extracted.take(230) + if (extracted.length > 230) "…" else "", 14f).apply {
                            background = shape(raised, 12)
                            setPadding(dp(12), dp(12), dp(12), dp(12))
                        }, top = 14)
                        area.put(label("Puede haber errores de lectura. Al corregir, solo se revisará el texto.", 13f, muted), top = 6)
                        area.put(button("Revisar y corregir texto", false) {
                            dialog.dismiss()
                            shieldInput(false, extracted)
                        }, top = 10)
                    }
                    val evidence = if (codes > 0 && report != null) {
                        val summary = listOf("Revisión local de QR", report.title) + report.domains + report.reasons + report.advice
                        Attachment("Resultado de Shield", (summary + extracted).joinToString("\n"))
                    } else if (extracted.isNotBlank()) Attachment("Texto reconocido", extracted)
                    else if (item.photo != null && max(item.photo.width, item.photo.height) > 768) {
                        val scale = 768.0 / max(item.photo.width, item.photo.height)
                        item.copy(photo = android.graphics.Bitmap.createScaledBitmap(item.photo,
                            (scale * item.photo.width).toInt(), (scale * item.photo.height).toInt(), true))
                    } else item
                    val image = evidence.photo != null
                    if (app.ready && !app.replying && (!image || app.hasVision)) {
                        val response = label("", 14f)
                        lateinit var explain: TextView
                        val title = when {
                            codes > 0 -> "Explicar el resultado con Qwen"
                            image -> "Analizar imagen con Qwen"
                            else -> "Pedir una segunda opinión a Qwen"
                        }
                        explain = button(title) {
                            explain.visibility = View.GONE
                            response.setText(R.string.shield_working)
                            val context = report?.reasons.orEmpty().joinToString(" ")
                            app.analyzeShield(shield.prompt + "\nSeñales locales que debes contrastar: " + context, evidence) { result ->
                                response.text = getString(R.string.shield_opinion, shield.opinion(result))
                            }
                        }
                        area.put(explain, top = 18)
                        area.put(response, top = 10)
                    } else area.put(label("Con el modelo local preparado podrás pedir una segunda opinión" +
                        if (image) " y analizar la imagen con visión." else ".", 13f, muted), top = 14)
                    area.put(button("Ya he interactuado con el mensaje", false) { dialog.dismiss(); incidents() }, top = 10)
                    area.put(button("Cerrar análisis", false) { dialog.dismiss() }, top = 8)
                }
            }.start()
        }
    }

    private fun incidents() = sheet("Creo que me han hackeado") { dialog ->
        put(label("Elige qué ha ocurrido para ver los pasos que puedes dar.", 14f, muted), bottom = 12)
        for ((title, steps) in shield.incidents) menuLink(Symbol.Info, title) {
            dialog.dismiss()
            sheet(title) { guide ->
                steps.forEachIndexed { index, step -> put(label("${index + 1}.  $step", 15f), top = 14) }
                put(button("Entendido") { guide.dismiss() }, top = 18)
            }
        }
    }

    private fun privacy() = sheet("Privacidad") { dialog ->
        fun showSettings(intent: Intent) {
            dialog.dismiss()
            try { startActivity(intent) }
            catch (_: ActivityNotFoundException) { notice("Abre los ajustes de privacidad desde el sistema.") }
        }
        val secure = getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure
        val audio = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        menuLink(Symbol.Text, "Ocultar datos") { dialog.dismiss(); reviewText(input.text.toString()) }
        menuLink(Symbol.Lock, if (access.enabled) "Desactivar bloqueo de X7" else "Activar bloqueo de X7") {
            access.authenticate(!access.enabled) { error ->
                if (error != null) notice(error)
                else {
                    protectWindows()
                    dialog.dismiss()
                    notice(if (access.enabled) "X7 se bloqueará al salir." else "Bloqueo de X7 desactivado.")
                }
            }
        }
        put(label("Al volver a X7, usa la huella, el reconocimiento facial compatible o el código del dispositivo.", 14f, muted), top = 4, bottom = 20)
        put(label("En este dispositivo", 17f, ink, true), bottom = 6)
        item("Bloqueo de pantalla", if (secure) "Configurado" else "Revisar")
        item("Micrófono de X7", if (audio) "Permitido" else "Sin acceso")
        item("Historial de chats", "Cifrado local")
        item("Análisis de Shield", "Sin historial")
        put(label("Estos datos describen el bloqueo y los permisos de X7. No permiten descartar programas espía.", 14f, muted), top = 12)
        put(label("Revisar otras apps", 17f, ink, true), top = 20)
        put(label("En los ajustes de privacidad, revisa quién ha accedido al micrófono, la cámara y la ubicación. Si tu Android no muestra el panel, consulta el gestor de permisos.", 14f, muted), top = 8)
        put(button("Abrir privacidad de Android") {
            showSettings(Intent(android.provider.Settings.ACTION_PRIVACY_SETTINGS))
        }, top = 16)
        put(button("Permisos de X7", false) {
            showSettings(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, top = 8)
    }

    private fun updateSidebar() {
        sidebar.removeAllViews()
        sidebar.visibility = if (wide && !hideSidebar && app.ready) View.VISIBLE else View.GONE
        if (sidebar.visibility == View.GONE) return
        val entries = column().apply {
            menuLink(Symbol.New, "Nuevo chat") { hideKeyboard(); app.select() }
            navigation(null)
            put(label("Historial", 15f, muted, true), left = 10, top = 8, bottom = 6)
            historyEntries(null)
        }
        sidebar.put(ScrollView(this).apply { addView(entries) }, MATCH, 0, 1f)
    }

    private fun history() = sheet("X7 Private AI") { dialog ->
        if (app.ready) put(button("Nuevo chat") { dialog.dismiss(); app.select() }, bottom = 10)
        navigation(dialog)
        if (app.ready) {
            put(label("Historial", 15f, muted, true), left = 9, top = 6)
            historyEntries(dialog)
        }
    }

    private fun LinearLayout.historyEntries(dialog: Dialog?) {
        if (app.chats.isEmpty()) put(label("Aquí aparecerán tus conversaciones.", 14f, muted), left = 10, top = 12)
        val date = DateTimeFormatter.ofPattern("d MMM · HH:mm", es).withZone(ZoneId.systemDefault())
        for (chat in app.chats) {
            val entry = row()
            val summary = column().apply {
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = press(if (chat.id == app.chat.id) raised else Color.TRANSPARENT, 8)
                isFocusable = true
                put(label(chat.title, 14f, ink, chat.id == app.chat.id).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                put(label(date.format(Instant.parse(chat.updated)), 12f, muted), top = 6)
                setOnClickListener {
                    hideKeyboard()
                    dialog?.dismiss()
                    if (chat.id != app.chat.id) app.select(chat)
                }
                isEnabled = !app.replying
            }
            entry.put(summary, 0, WRAP, 1f)
            if (!app.replying) entry.put(icon(Symbol.Delete, "Eliminar conversación", muted, 19) {
                AlertDialog.Builder(this@MainActivity).setTitle("¿Eliminar este chat?")
                    .setMessage("Se borrará el historial de esta conversación en el dispositivo.")
                    .setNegativeButton("Cancelar", null).setPositiveButton("Eliminar") { _, _ ->
                        dialog?.dismiss()
                        app.delete(chat)
                        updateSidebar()
                    }.show().also { trackAlert(it) }
            }, dp(48), dp(48))
            put(entry, top = 4)
        }
    }

    private fun settings(modelsOnly: Boolean = false) = sheet(if (modelsOnly) "Modelos" else "Ajustes") { dialog ->
        if (!modelsOnly) {
            put(trialNotice(), bottom = 20)
            put(label("Instrucciones personalizadas", 18f, ink, true))
            put(label("Se añaden a todas las conversaciones y se guardan solo en este dispositivo.", 13f, muted), top = 5)
            val instructions = editField("Por ejemplo: responde en español, tono cercano, sin listas largas", app.customInstructions, 3)
            put(instructions, top = 10)
            put(button("Guardar instrucciones") {
                app.saveInstructions(instructions.text.toString())
                dialog.dismiss()
                Toast.makeText(this@MainActivity, "Instrucciones guardadas.", Toast.LENGTH_SHORT).show()
            }, top = 8)
            put(label("Habilidad activa", 18f, ink, true), top = 20)
            put(button(app.activeSkill?.let { "Quitar: ${it.name}" } ?: "Elegir habilidad", false) {
                dialog.dismiss()
                if (app.activeSkill != null) app.setSkill(null) else skills()
            }, top = 6)
        }
        put(label("Modelo local", 18f, ink, true), top = if (modelsOnly) 0 else 22)
        put(row().apply {
            put(glyph(Symbol.Model, actionBlue, 23), dp(32), dp(36))
            put(label("Qwen 3.5 4B", 19f, ink, true), 0, WRAP, 1f, left = 5)
            if (app.ready) put(glyph(Symbol.Check, actionBlue, 19), dp(28), dp(28))
        }, bottom = 5)
        val (threads, batchThreads) = app.cpuPlan()
        val profile = app.calibration
        item("Procesador", app.chip)
        item("Motor activo", if (app.ready) app.backend else "Sin iniciar")
        item("Hilos de CPU", "$batchThreads lectura · $threads chat")
        item("Modelo", "Q4_K_M · 2,74 GB")
        item("Fotos", if (app.hasVision) "Activadas · 672 MB" else "Opcional · Adjuntar")
        item("Dictado", "Whisper Tiny · incluido")
        item("Contexto", "4096 tokens")
        if (profile.graphics.isNotBlank()) item("GPU", profile.graphics)
        put(label("Pruebas del dispositivo", 18f, ink, true), top = 18)
        for (trial in profile.trials) {
            val name = if (trial.gpu) "Vulkan · ${trial.layers} capas" else "CPU · ${trial.threads} hilos"
            item(if (trial == profile.best) "✓ $name" else name, if (!trial.valid) "Sin validar" else
                String.format(es, "%.1f t/s · %.2f s", trial.speed, trial.first / 1000))
        }
        if (profile.trials.isNotEmpty()) put(label(
            "Velocidad y primer token en dos pasadas. Se elige el menor tiempo estimado para 64 tokens. El calor o el ahorro de batería pueden reducir los hilos.", 13f, muted), top = 8)
        put(label("NPU y otros aceleradores", 16f, ink, true), top = 20)
        put(label(profile.neural.ifBlank { "Sin medición disponible" }, 13f, ink).apply {
            typeface = resources.getFont(R.font.ibmplexmono)
        }, top = 7)
        val options = if (Engine.baseline) "Se usa la CPU en modo compatible." else "Se compara la CPU con Vulkan si está disponible."
        put(label("La prueba de NNAPI mide una convolución. $options", 13f, muted), top = 7)
        if (profile.note.isNotBlank()) put(label(profile.note, 14f, actionBlue), top = 10)
        if (app.ready && !app.replying) put(button("Volver a medir") {
            dialog.dismiss()
            app.recalibrate()
        }, top = 16)
        if (modelsOnly) return@sheet
        put(label("Privacidad", 16f, ink, true), top = 22)
        put(label("Al descargar el modelo o activar fotos, Hugging Face y su red de distribución reciben tu IP y el nombre del archivo solicitado. X7 procesa los chats, los adjuntos y el dictado en el dispositivo. El historial se cifra y se excluye de las copias de seguridad. Tu teclado tiene sus propios ajustes de privacidad.", 14f, muted).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        }, top = 7, bottom = 16)
        put(button("Licencias", false) {
            dialog.dismiss()
            sheet("Licencias") {
                put(label("X7 Private AI Community · AGPL-3.0-only", 16f, ink, true))
                put(label("© 2026 Neux7z SL. Puedes usar, modificar y redistribuir el código de X7 bajo la licencia GNU AGPLv3. Se ofrece sin garantía en la medida permitida por la ley. Los modelos y componentes de terceros conservan sus licencias.", 14f, muted), top = 8)
                put(button("Código fuente en GitHub", false) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SYLVARCON2049/X7-Private-AI-Community")))
                    } catch (_: ActivityNotFoundException) {
                        notice("No hay navegador disponible.")
                    }
                }, top = 12)
                put(label(assets.open("agpl-license.txt").bufferedReader().use { it.readText() }, 12f, muted), top = 12)
                put(label("Qwen 3.5 4B · Qwen Team\nConversión GGUF · Unsloth", 15f, ink, true), top = 18)
                put(label(assets.open("qwen-license.txt").bufferedReader().use { it.readText() }, 12f, muted), top = 12)
                put(label("ZXing Core 3.5.3 · Apache 2.0\nCopyright ZXing authors", 14f, ink, true), top = 18)
                put(label("Tesseract4Android 4.9.0 · Tesseract OCR · tessdata_fast (es/en)", 14f, ink, true), top = 18)
                for (file in listOf("tessdata-license.txt", "ocr-notices.txt")) {
                    put(label(assets.open("tessdata/$file").bufferedReader().use { it.readText() }, 12f, muted), top = 12)
                }
                put(label("llama.cpp · b13604", 15f, ink, true), top = 22)
                for (id in listOf("llama", "whisper", "whisper-cpp", "spacegrotesk", "inter", "ibmplexmono", "vulkan")) {
                    if (id != "llama") put(label(id, 15f, ink, true), top = 22)
                    put(label(assets.open("$id-license.txt").bufferedReader().use { it.readText() }, 12f, muted), top = 12)
                }
            }
        })
        put(label("X7 Private AI · " + BuildConfig.VERSION_NAME, 12f, muted).apply { gravity = Gravity.CENTER }, top = 16)
    }

    private fun LinearLayout.item(key: String, value: String) {
        val line = row().apply {
            put(label(key, 13f, muted), 0, WRAP, 1f, right = 6)
            put(label(value, 13f, ink).apply { gravity = Gravity.END; typeface = resources.getFont(R.font.ibmplexmono) }, 0, WRAP, 1.32f)
        }
        put(line, top = 10, bottom = 6)
    }

    private fun skills() = sheet("Habilidades") { dialog ->
        put(label("Una habilidad antepone una instrucción fija a cada mensaje. Se queda activa hasta que la cambies.", 13.5f, muted), bottom = 12)
        put(label("Integradas", 16f, ink, true), top = 2)
        for (skill in Skills.builtIn) skillRow(skill, dialog, null)
        put(label("Mis habilidades", 16f, ink, true), top = 18)
        if (app.prefs.userSkills.isEmpty()) put(label("Todavía no hay. Crea la tuya con la instrucción que quieras.", 13.5f, muted), top = 6)
        for (user in app.prefs.userSkills.toList()) {
            val skill = Skill(user.id, user.name,
                user.prompt.lineSequence().firstOrNull()?.take(64).orEmpty(), user.prompt, Symbol.Spark)
            skillRow(skill, dialog) { dialog.dismiss(); skillEditor(user) }
        }
        put(button("Crear habilidad", false) { dialog.dismiss(); skillEditor(null) }, top = 14)
    }

    private fun LinearLayout.skillRow(skill: Skill, dialog: Dialog, onEdit: (() -> Unit)?) {
        val active = app.activeSkill?.id == skill.id
        val tint = if (active) actionBlue else ink
        val card = row().apply {
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = press(if (active) surface else Color.TRANSPARENT, 10, if (active) actionBlue else border)
            isFocusable = true
            put(glyph(skill.symbol, tint, 19).apply {
                background = shape(Color.argb(24, Color.red(tint), Color.green(tint), Color.blue(tint)), 6)
            }, dp(34), dp(34))
            val texts = column()
            texts.put(label(skill.name, 15f, ink, true), WRAP)
            if (skill.hint.isNotBlank()) texts.put(label(skill.hint, 12.5f, muted), WRAP, top = 2)
            put(texts, 0, WRAP, 1f, left = 12)
            when {
                onEdit != null -> put(icon(Symbol.Edit, "Editar habilidad", muted, 17) { onEdit() }, dp(44), dp(44))
                active -> put(glyph(Symbol.Check, actionBlue, 18), dp(24), dp(24))
            }
            setOnClickListener {
                app.setSkill(if (active) null else skill)
                dialog.dismiss()
            }
        }
        put(card, top = 6)
    }

    private fun skillEditor(existing: UserSkill?) =
        sheet(if (existing == null) "Nueva habilidad" else "Editar habilidad") { dialog ->
            put(label("Mientras la habilidad esté activa, su instrucción se antepone a cada mensaje.", 13f, muted), bottom = 12)
            val name = editField("Nombre", existing?.name.orEmpty(), 1)
            val prompt = editField("Instrucción para la IA", existing?.prompt.orEmpty(), 4)
            put(name)
            put(prompt, top = 10)
            put(button("Guardar") {
                val value = name.text.toString().trim()
                val instruction = prompt.text.toString().trim()
                if (value.isEmpty() || instruction.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Escribe un nombre y una instrucción.", Toast.LENGTH_SHORT).show()
                    return@button
                }
                if (existing == null) app.prefs.addUserSkill(value, instruction)
                else app.prefs.updateUserSkill(existing.id, value, instruction)
                dialog.dismiss()
            }, top = 14)
        }

    private fun editField(hint: String, value: String, lines: Int) = EditText(this).apply {
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        setHint(hint)
        setText(value)
        setTextColor(ink)
        setHintTextColor(muted)
        textSize = 14.5f
        minLines = lines
        maxLines = 8
        background = shape(surface, 10, border)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun metrics(turn: Turn) = sheet("Rendimiento") {
        item("Modelo", "Qwen 3.5 4B")
        item("Primer token", seconds(turn.firstMs))
        item("Tiempo total", seconds(turn.totalMs))
        item("Respuesta", turn.count.toString() + " tokens")
        if (turn.count > 1) item("Generación", String.format(es, "%.1f tokens/s", turn.speed))
        put(label("Medido en este dispositivo. La velocidad se calcula desde el primer token generado.", 13f, muted), top = 14)
    }

    @Suppress("DEPRECATION")
    private fun dictate() {
        if (dictation.busy || app.replying || reading || !app.ready || !hasWindowFocus()) return
        hideKeyboard()
        voiceChat = app.chat.id
        val permission = android.Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) dictation.start()
        else requestPermissions(arrayOf(permission), 207)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 207) return
        if (results.firstOrNull() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notice("Para dictar, permite el micrófono en los ajustes de X7.")
        } else if (voiceChat == app.chat.id && !app.replying && app.ready && !reading) {
            if (hasWindowFocus()) dictation.start()
            else startDictationOnFocus = true
        }
    }

    private fun updateVoice() {
        voiceBar.removeAllViews()
        voiceBar.visibility = if (app.ready && dictation.busy) View.VISIBLE else View.GONE
        composer.visibility = if (app.ready && !dictation.busy) View.VISIBLE else View.GONE
        root.keepScreenOn = app.replying || app.preparing || dictation.recording
        if (dictation.busy) {
            voiceBar.put(icon(Symbol.Close, "Cancelar dictado", muted) { dictation.cancel() }, dp(48), dp(48))
            val status = if (dictation.recording) "Escuchando · ${dictation.seconds} / 30 s" else "Transcribiendo…"
            voiceBar.put(label(status, 14f, ink, true), 0, WRAP, 1f)
            if (dictation.recording) voiceBar.put(icon(Symbol.Check, "Terminar y transcribir", actionBlue, 24) {
                dictation.finish()
            }, dp(48), dp(48))
        }
        updateButton()
    }

    private fun reviewText(initial: String, marks: String = "") {
        sheet("Ocultar datos") { dialog ->
            put(label("Busca correos, teléfonos, DNI, NIE e IBAN españoles en este dispositivo. Solo se revisa el texto.", 14f, muted))
            val source = editField("Pega o escribe aquí el texto", initial, 3)
            val terms = editField("Un término por línea", marks, 2)
            put(source, top = 14)
            put(label("Otros datos que quieras ocultar", 15f, ink, true), top = 18)
            put(label("Escribe los nombres, direcciones o diagnósticos tal como aparecen. Hasta 64 términos.", 13f, muted), top = 4)
            put(terms, top = 8)
            val warning = label("", 14f, muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            put(warning, top = 8)
            put(button("Revisar texto") {
                val text = source.text.toString()
                val manual = terms.text.toString()
                val result = PrivacyReview.prepare(text, manual)
                when {
                    text.isBlank() -> warning.setText(R.string.privacy_blank)
                    result == null -> warning.setText(R.string.privacy_invalid)
                    result.isEmpty() -> warning.setText(R.string.privacy_none)
                    else -> {
                        dialog.dismiss()
                        previewText(result, text, manual)
                    }
                }
            }, top = 8)
        }
    }

    private fun previewText(masked: String, text: String, terms: String) {
        sheet("Vista previa") { dialog ->
            put(label("Comprueba los datos que quedan antes de compartir. Ocultar datos no garantiza el anonimato.", 14f, muted))
            put(label(masked, 16f).apply {
                background = shape(surface, 12, border)
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }, top = 16)
            val copy = button("Copiar texto") {
                val clip = ClipData.newPlainText("X7", masked)
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                notice("Texto de la vista previa copiado.")
            }
            val share = button("Compartir texto", false) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, masked)
                try { startActivity(Intent.createChooser(send, "Compartir texto revisado")) }
                catch (_: ActivityNotFoundException) { notice("No hay una aplicación disponible para compartir.") }
            }
            val actions = listOf(copy, share)
            actions.forEach { it.isEnabled = false; it.alpha = .42f }
            put(CheckBox(this@MainActivity).apply {
                setText(R.string.privacy_confirm)
                setTextColor(ink)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    actions.forEach { it.isEnabled = checked; it.alpha = if (checked) 1f else .42f }
                }
            }, top = 12)
            actions.forEach { put(it, top = 8) }
            put(button("Editar", false) { dialog.dismiss(); reviewText(text, terms) }, top = 8)
        }
    }

    private fun exportAnswer(answer: String) = sheet("Usar en otra app") { dialog ->
        menuLink(Symbol.Lock, "Ocultar datos") { dialog.dismiss(); reviewText(answer) }
        put(label("Solo se compartirá esta respuesta. La otra app puede sincronizarla. Revisa el contenido antes de enviar o guardar.", 14f, muted), bottom = 16)
        fun open(target: Intent) {
            dialog.dismiss()
            try { startActivity(target) }
            catch (_: Exception) { notice("No hay una aplicación disponible para esta acción.") }
        }
        val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:?body=" + Uri.encode(answer)))
        val gmail = Intent(mail).setPackage("com.google.android.gm")
        if (gmail.resolveActivity(packageManager) != null) {
            put(button("Redactar en Gmail") { open(gmail) }, bottom = 8)
        }
        put(button("Redactar correo", false) { open(mail) }, bottom = 8)
        put(button("Preparar evento", false) {
            open(Intent(Intent.ACTION_INSERT).apply {
                type = "vnd.android.cursor.item/event"
                putExtra(CalendarContract.Events.TITLE, answer.lineSequence().first().take(80))
                putExtra(CalendarContract.Events.DESCRIPTION, answer)
            })
        }, bottom = 8)
        put(button("Compartir texto", false) {
            open(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, answer)
            }, "Compartir respuesta"))
        })
    }

    private fun notice(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    private fun updateAttachment() {
        val item = attachment
        attachmentBar.removeAllViews()
        attachmentBar.visibility = if (app.ready && (item != null || reading)) View.VISIBLE else View.GONE
        input.hint = composerHint()
        if (reading) {
            attachmentBar.put(label("Preparando en el dispositivo…", 14f, muted), 0, dp(44), 1f)
        } else if (item != null) {
            val preview = item.photo?.let { bitmap ->
                ImageView(this).apply { setImageBitmap(bitmap); scaleType = ImageView.ScaleType.CENTER_CROP }
            } ?: glyph(Symbol.Text, actionBlue)
            attachmentBar.put(preview, dp(40), dp(40), right = 10)
            val details = column().apply {
                put(label(item.name, 14f, ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                put(label(item.detail, 12f, if (item.partial) actionBlue else muted))
                setOnClickListener {
                    sheet("Vista previa") {
                        if (item.photo != null) put(ImageView(this@MainActivity).apply {
                            setImageBitmap(item.photo); adjustViewBounds = true
                        }) else put(label(item.text, 14f))
                    }
                }
            }
            attachmentBar.put(details, 0, WRAP, 1f)
            attachmentBar.put(icon(Symbol.Shield, "Analizar con X7 Shield", actionBlue) { analyze(item) }, dp(48), dp(48))
            attachmentBar.put(icon(Symbol.Close, "Quitar adjunto", muted) {
                attachment = null
                updateAttachment()
                updateButton()
            }, dp(48), dp(48))
        }
    }

    private fun attachMenu() {
        if (reading || !app.ready || app.replying || dictation.busy) return
        sheet("Adjuntar") { dialog ->
            fun choose(kind: String, request: Int) {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = kind
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }
                try { startActivityForResult(picker, request) }
                catch (_: Exception) { notice("No se pudo abrir el selector de archivos.") }
            }
            fun option(symbol: Symbol, title: String, detail: String, onSelect: () -> Unit) {
                put(row().apply {
                    background = press(radius = 14)
                    isFocusable = true
                    setPadding(dp(6), dp(12), dp(6), dp(12))
                    put(glyph(symbol, ink, 22), dp(26), dp(26))
                    put(column().apply {
                        put(label(title, 15f, ink, true))
                        put(label(detail, 13f, muted), top = 4)
                    }, 0, WRAP, 1f, left = 14)
                    setOnClickListener { dialog.dismiss(); onSelect() }
                })
            }
            option(Symbol.Lock, "Ocultar datos", "Revisar el borrador antes de compartir") { reviewText(input.text.toString()) }
            if (app.hasVision) {
                option(Symbol.Photo, "Elegir foto", "Analizar una imagen sin conexión") { choose("image/*", 205) }
            } else {
                val photos = ModelAsset.PHOTOS
                option(Symbol.Photo, "Analizar una foto", downloadTitle(photos)) {
                    sheet("Activar fotos") { setup ->
                        put(label("Descarga el complemento de visión por Wi-Fi desde Hugging Face. Las fotos se procesan en este dispositivo.", 14f, muted), bottom = 16)
                        put(button(downloadTitle(photos)) {
                            setup.dismiss()
                            app.downloadModel(photos)
                        }, bottom = 8)
                        put(button("Ya tengo el archivo de fotos", false) { setup.dismiss(); choose("*/*", 206) }, bottom = 8)
                        if (photos.partial(noBackupFilesDir).exists()) put(button("Borrar descarga parcial", false) {
                            setup.dismiss()
                            discardDownload(photos)
                        })
                    }
                }
            }
            option(Symbol.Text, "Elegir archivo", "PDF, TXT, MD, CSV o JSON") { choose("*/*", 205) }
            option(Symbol.Grid, "Habilidades", app.activeSkill?.name ?: "Redactar, traducir, planificar y más") { skills() }
            val details = label("Se guarda el nombre del archivo en la conversación. Se leen hasta 12 páginas y 6.000 caracteres. En PDF sin texto se usa la imagen de la primera página.", 13f, muted).apply {
                visibility = View.GONE
            }
            put(row().apply {
                background = press(radius = 14)
                isFocusable = true
                put(label("Un archivo por mensaje · Hasta 16 MB", 12.5f, muted), 0, WRAP, 1f, left = 6)
                val info = glyph(Symbol.Info, muted, 17)
                put(info, dp(40), dp(48))
                setOnClickListener {
                    details.visibility = if (details.visibility == View.GONE) View.VISIBLE else View.GONE
                }
            }, top = 6)
            put(details, left = 6, right = 6)
        }
    }

    private fun loadAttachment(uri: Uri, vision: Boolean = false) {
        if (reading || app.download != null || uri.scheme != "content") return
        val id = app.chat.id
        reading = true
        updateAttachment()
        updateButton()
        Thread {
            var needsVision = vision
            val result = runCatching {
                if (vision) { app.prepareVision(uri); null }
                else Attachment.read(applicationContext, uri).also {
                    if (it.photo != null) { needsVision = true; check(app.hasVision) }
                }
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                reading = false
                if (id == app.chat.id) result.onSuccess {
                    if (it != null) attachment = it else notice("Análisis de fotos activado.")
                }.onFailure {
                    notice(if (vision) "El complemento de fotos no coincide o falta espacio. Prueba a descargarlo desde Adjuntar."
                    else if (needsVision) "Activa las fotos en Adjuntar y vuelve a elegir el archivo."
                    else "No se pudo abrir. Elige un formato compatible de hasta 16 MB.")
                }
                updateAttachment()
                updateButton()
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveShared(intent)
    }

    @Suppress("DEPRECATION")
    private fun receiveShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        if (access.locked || !active) {
            pendingShare = intent
            return
        }
        val audio = intent.type?.startsWith("audio/") == true || intent.type == "application/ogg"
        val review = audio || intent.component?.className == "$packageName.ShieldShare" ||
            !app.ready || protection.getBoolean("reviewShared", false)
        if (reading || dictation.busy || app.replying || (!review && (attachment != null || input.text.isNotBlank()))) {
            notice("Termina el mensaje actual antes de compartir otro adjunto.")
            return
        }
        runCatching {
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri != null) {
                require(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && uri.scheme == "content")
                if (review) root.post { shieldFile(uri, audio) }
                else loadAttachment(uri)
            } else {
                val text = requireNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)).toString()
                val item = Attachment.document("Texto compartido", text)
                if (review) root.post { analyze(item) }
                else {
                    attachment = item
                    updateAttachment()
                    updateButton()
                }
            }
        }.onFailure { notice("No se pudo abrir el contenido compartido.") }
        setIntent(Intent(Intent.ACTION_MAIN))
    }

    private fun chooseModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        startActivityForResult(intent, 204)
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (access.locked || !active) pendingResult = { handleSelection(requestCode, data) }
        else handleSelection(requestCode, data)
    }

    private fun handleSelection(requestCode: Int, data: Intent?) {
        if (requestCode in 207..208) data?.data?.let { shieldFile(it, requestCode == 208) }
        if (requestCode == 204) data?.data?.let { app.importModel(it) }
        if (requestCode in 205..206) data?.data?.let { loadAttachment(it, requestCode == 206) }
    }
}
