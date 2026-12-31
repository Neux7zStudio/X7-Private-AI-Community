package com.x7.privateai

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.util.AtomicFile
import android.util.Log
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.storage.StorageManager
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.Executors

object Engine {
    private external fun hasFastArm(): Boolean
    val baseline = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && !runCatching {
        System.loadLibrary("x7arch")
        hasFastArm()
    }.getOrDefault(false)
    val available = runCatching { System.loadLibrary(if (baseline) "x7cpu" else "x7ai") }.isSuccess
    external fun open(path: String, gpu: Boolean): Boolean
    external fun gpu(): String
    external fun neural(): String
    external fun measure(threads: Int, batch: Int): DoubleArray
    external fun clear()
    external fun close()
    external fun count(prompt: ByteArray): Int
    external fun interrupt(value: Boolean)
    external fun generate(prompt: ByteArray, limit: Int, threads: Int, batchThreads: Int, stream: Stream): Int
    external fun generateImage(prompt: ByteArray, projector: String, rgb: ByteArray, width: Int, height: Int,
                               limit: Int, threads: Int, batchThreads: Int, stream: Stream): Int
    external fun chatPrompt(instructions: String?, skill: String?, questions: Array<String>,
                            answers: Array<String>, query: String): String
    external fun splitReasoning(answer: String): Array<String>
    external fun followUps(answer: String, max: Int): Array<String>
    external fun skills(): Array<Array<String>>
    fun interface Stream { fun emit(bytes: ByteArray) }
}

class PrivateApp : Application() {
    private val worker = Executors.newSingleThreadExecutor()
    private val disk = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val history by lazy { History(this) }
    val prefs by lazy { Preferences(this) }
    var activeSkill: Skill? = null
        private set
    private val model by lazy { File(noBackupFilesDir, MODEL_FILE) }
    private val projector by lazy { File(noBackupFilesDir, VISION_FILE) }
    val hasVision get() = projector.length() == VISION_SIZE
    private val profile by lazy { AtomicFile(File(noBackupFilesDir, "device.json")) }
    private var service: ServiceConnection? = null
    private var focused = false
    private var pendingTest = false
    private var partial = Calibration()
    @Volatile var calibration = Calibration()
        private set
    val calibrating get() = service != null
    val backend get() = when {
        Engine.baseline -> "CPU · ARM64"
        calibration.best?.gpu == true -> "GPU · Vulkan"
        else -> "CPU"
    }
    private val timeout = Runnable { cancelTest("La prueba superó el tiempo disponible.") }
    private var canSave = false
    val chats = mutableListOf<Chat>()
    var chat = Chat()
        private set
    var ready = false
        private set
    var preparing = true
        private set
    var progress = "Abriendo el chat…"
        private set
    var replying = false
        private set
    var stopping = false
        private set
    var onChange: ((Boolean) -> Unit)? = null
    val hasModel get() = model.length() == MODEL_SIZE
    var download: ModelDownload? = null
        private set
    var percent = 0
        private set
    var onDownload: ((Int) -> Unit)? = null
    val chip get() = when {
        Build.DEVICE == "rothko" && Build.MODEL == "2407FPN8EG" -> "Dimensity 9300+"
        Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != Build.UNKNOWN -> Build.SOC_MODEL
        else -> Build.HARDWARE
    }

    fun cpuPlan(): Pair<Int, Int> {
        val power = getSystemService(PowerManager::class.java)
        val budget = Runtime.getRuntime().availableProcessors().coerceIn(1,8)
        val limited = power.isPowerSaveMode || power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        return if (limited) minOf(2,budget) to minOf(4,budget)
        else calibration.best?.let { minOf(it.threads, budget) to minOf(it.batch, budget) }
            ?: (minOf(4,budget) to budget)
    }
    private val unload = Runnable { if (!replying && ready) worker.execute { Engine.close() } }

    private var started = false

    override fun onCreate() {
        super.onCreate()
        if (getProcessName() == packageName && !getSharedPreferences("access", MODE_PRIVATE).getBoolean("locked", false)) start()
    }

    fun start() {
        if (started) return
        started = true
        worker.execute {
            runCatching { prefs.load() }
            val existing = runCatching { history.read() }
            main.post {
                existing.onSuccess { chats.addAll(it); canSave = true }
                    .onFailure { notifyUser("No se pudo abrir el historial. No se sobrescribirá.") }
                onChange?.invoke(false)
            }
            prepareModel()
        }
    }

    fun foreground(active: Boolean) {
        main.removeCallbacks(unload)
        if (!active) {
            download?.paused = true
            focused = false
            if (calibrating) {
                disconnect()
                pendingTest = true
                progress = "La prueba continuará cuando vuelvas."
            }
            main.postDelayed(unload, 45000)
        }
    }

    fun focus(visible: Boolean) {
        focused = visible
        if (visible && pendingTest) startTest()
    }

    fun downloadModel(request: ModelAsset) {
        val photos = request == ModelAsset.PHOTOS
        if (preparing || replying || ready != photos || (if (photos) hasVision else hasModel)) return
        if (!photos && !Engine.available) {
            progress = "El procesador de este dispositivo no es compatible con esta versión de X7."
            onChange?.invoke(false)
            return
        }
        val manager = getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork
        val capabilities = manager.getNetworkCapabilities(network)
        val asset = if (!hasVision) ModelAsset.PHOTOS else request
        val remaining = request.remaining(noBackupFilesDir)
        val total = request.downloadSize
        val previous = total - remaining - asset.saved(noBackupFilesDir)
        if (remaining > 0 && (network == null || capabilities == null ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))) {
            val hint = "Conéctate a una red Wi-Fi sin límite de datos para descargar."
            if (photos) notifyUser(hint) else { progress = hint; onChange?.invoke(false) }
            return
        }
        val job = ModelDownload(asset, request)
        download = job
        ready = false
        preparing = true
        percent = (100 * (total - remaining) / total).toInt()
        progress = if (remaining == 0L) "Verificando el archivo…" else "Mantén X7 abierto. Si sales, podrás reanudar la descarga."
        onChange?.invoke(false)
        worker.execute {
            val problem = try {
                val storage = getSystemService(StorageManager::class.java)
                val available = storage.getAllocatableBytes(storage.getUuidForPath(noBackupFilesDir))
                if (remaining > 0 && available < remaining + 128L * 1024 * 1024) throw ModelDownload.NoSpace()
                job.install(noBackupFilesDir, { checkNotNull(network).openConnection(it) as HttpURLConnection }) { value ->
                    main.post {
                        if (download !== job) return@post
                        percent = ((100 * previous + value * asset.size) / total).toInt()
                        if (percent == 100) {
                            progress = "Verificando el archivo…"
                            onChange?.invoke(false)
                        } else onDownload?.invoke(percent)
                    }
                }
                ""
            } catch (_: ModelDownload.InvalidFile) {
                "La verificación falló. Se descartó el archivo. Vuelve a descargarlo."
            } catch (_: ModelDownload.NoSpace) {
                "Falta espacio. Libera almacenamiento para la descarga de ${request.downloadLabel} y vuelve a intentarlo."
            } catch (_: Exception) {
                if (job.paused) "Descarga en pausa. Puedes continuar cuando quieras."
                else "Descarga interrumpida. Comprueba el Wi-Fi y el espacio disponible."
            }
            main.post {
                download = null
                preparing = false
                ready = photos
                progress = problem
                if (photos) notifyUser(problem.ifEmpty { "Fotos activadas. Ya puedes elegir una foto." })
                if (!photos && problem.isEmpty() && asset == ModelAsset.PHOTOS) {
                    if (!job.paused) downloadModel(ModelAsset.CHAT)
                    else {
                        progress = "Descarga en pausa. Puedes continuar cuando quieras."
                        onChange?.invoke(false)
                    }
                } else if (!photos && problem.isEmpty()) importModel()
                else onChange?.invoke(false)
            }
        }
    }

    fun importModel(uri: Uri? = null) {
        if (preparing || replying || ready) return
        if (uri != null && uri.scheme != "content") return
        preparing = true
        progress = "Comprobando el archivo…"
        onChange?.invoke(false)
        worker.execute { prepareModel(uri) }
    }

    private fun prepareModel(uri: Uri? = null) {
        var problem = ""
        try {
            if (!hasModel) {
                val input = uri?.let { contentResolver.openInputStream(it) }
                if (input == null) {
                    problem = "Descarga Qwen 3.5 4B y visión una sola vez. Podrás conversar, analizar fotos y dictar sin conexión."
                } else {
                    input.use { verifyModel(it) }
                    ModelAsset.CHAT.partial(noBackupFilesDir).delete()
                }
            }
            if (hasModel) {
                if (!Dictation.hasModel(this)) {
                    main.post { progress = "Preparando el dictado con Whisper…"; onChange?.invoke(false) }
                    runCatching { Dictation.prepareModel(this) }.onFailure {
                        main.post { notifyUser("No se pudo preparar el dictado. Se reintentará al usar el micrófono.") }
                    }
                }
                main.post { progress = "Preparando Qwen 3.5…"; onChange?.invoke(false) }
                if (!Engine.available) problem = "No se pudo iniciar el motor en este dispositivo."
                else {
                    val saved = runCatching { Calibration.read(String(profile.readFully())) }.getOrNull()
                    if (saved == null) {
                        main.post { startTest() }
                        return
                    }
                    calibration = saved
                    if (!openChat()) problem = "No se pudo cargar el modelo. Libera memoria y vuelve a probar."
                }
            }
        } catch (_: IllegalArgumentException) {
            problem = "El archivo no coincide con la versión verificada de Qwen 3.5 4B."
        } catch (_: LinkageError) {
            problem = "El motor no es compatible con este dispositivo."
        } catch (_: Exception) {
            problem = "No se pudo leer el modelo. Revisa el archivo y el espacio disponible."
        }
        main.post {
            preparing = false
            ready = problem.isEmpty() && hasModel
            progress = problem
            onChange?.invoke(false)
        }
    }

    private fun persist(value: Calibration) {
        calibration = value
        runCatching {
            val out = profile.startWrite()
            try {
                out.write(value.json().toByteArray())
                profile.finishWrite(out)
            } catch (e: Exception) {
                profile.failWrite(out)
                throw e
            }
        }.onFailure { main.post { notifyUser("No se pudo guardar el ajuste del motor.") } }
    }

    private fun openChat(): Boolean {
        if (calibration.best?.gpu == true) {
            if (Engine.open(model.absolutePath, true)) return true
            persist(calibration.copy(allowGpu = false, note = "Vulkan no se pudo abrir. Se utiliza la CPU."))
        }
        return Engine.open(model.absolutePath, false)
    }

    fun recalibrate() {
        if (!ready || replying || preparing) return
        ready = false
        preparing = true
        progress = "Liberando memoria…"
        onChange?.invoke(false)
        worker.execute {
            Engine.close()
            main.post { startTest() }
        }
    }

    private fun startTest() {
        if (calibrating) return
        pendingTest = !focused || getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (pendingTest) {
            progress = "Esperando a que el chat esté visible…"
            onChange?.invoke(false)
            return
        }
        val power = getSystemService(PowerManager::class.java)
        if (power.isPowerSaveMode || power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
            finishTest(calibration.copy(note = "Repite la prueba sin ahorro de batería y cuando se enfríe el dispositivo."))
            return
        }
        progress = "Ajustando el motor a este dispositivo…"
        partial = Calibration()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (service !== this) return
                val current = this
                val listener = Messenger(Handler(Looper.getMainLooper()) { msg ->
                    if (current !== service) return@Handler true
                    val stage = msg.data.getString("stage") ?: return@Handler true
                    val sample = runCatching { Calibration.read(msg.data.getString("calibration").orEmpty()) }
                        .getOrNull() ?: return@Handler true
                    partial = sample
                    if (stage == "done") finishTest(sample)
                    else { progress = stage; onChange?.invoke(false) }
                    true
                })
                runCatching { Messenger(binder).send(Message.obtain().apply { replyTo = listener }) }
                    .onFailure { cancelTest("No se pudo iniciar la prueba.") }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                if (service === this) cancelTest("Un controlador interrumpió la prueba.")
            }
        }
        service = connection
        onChange?.invoke(false)
        main.postDelayed(timeout, 300000)
        val bound = runCatching {
            bindService(Intent(this, CalibrationService::class.java), connection, BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) cancelTest("No se pudo iniciar la prueba.")
    }

    fun cancelTest(reason: String = "Se omitió la prueba.") {
        if (!calibrating) return
        val safe = if (partial.best == null) calibration else partial
        finishTest(safe.copy(note = reason), remember = reason == "Se omitió la prueba." || calibration.best != null)
    }

    private fun disconnect() {
        main.removeCallbacks(timeout)
        val active = service
        service = null
        if (active != null) runCatching { unbindService(active) }
    }

    private fun finishTest(sample: Calibration, remember: Boolean = sample.note.isBlank() && sample.best != null) {
        disconnect()
        progress = "Iniciando el chat…"
        onChange?.invoke(false)
        worker.execute {
            if (remember) persist(sample) else calibration = sample
            val opened = runCatching { openChat() }.getOrDefault(false)
            Log.i("X7Bench", "chat=$backend loaded=$opened")
            main.post {
                preparing = false
                ready = opened
                progress = if (opened) "" else "No se pudo cargar el modelo. Libera memoria y vuelve a probar."
                onChange?.invoke(false)
            }
        }
    }

    fun prepareVision(uri: Uri) {
        if (hasVision) return
        require(uri.scheme == "content")
        val input = requireNotNull(contentResolver.openInputStream(uri))
        input.use { verifyModel(it, projector, VISION_SIZE, VISION_HASH) }
        ModelAsset.PHOTOS.partial(noBackupFilesDir).delete()
    }

    private fun verifyModel(input: InputStream, target: File = model, size: Long = MODEL_SIZE, expected: String = MODEL_HASH) {
        val temp = File(noBackupFilesDir, target.name + ".tmp")
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val block = ByteArray(1024 * 1024)
            var copied = 0L
            var last = -1
            temp.outputStream().use { out ->
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    copied += n
                    require(copied <= size)
                    hash.update(block, 0, n)
                    out.write(block, 0, n)
                    val pct = (copied * 100 / size).toInt()
                    if (target == model && pct / 5 != last) {
                        last = pct / 5
                        main.post { progress = "Verificando el modelo · $pct %"; onChange?.invoke(false) }
                    }
                }
                out.fd.sync()
            }
            val digest = hash.digest().joinToString("") { "%02x".format(it) }
            require(copied == size && digest == expected)
            check(temp.renameTo(target))
        } finally {
            temp.delete()
        }
    }

    fun select(next: Chat = Chat()) {
        if (replying) return
        if (ready) worker.execute { Engine.clear() }
        chat = next
        onChange?.invoke(false)
    }

    fun clearTemporary() {
        if (!chat.temporary) return
        if (replying) stop()
        chat = Chat(temporary = true)
        if (ready) worker.execute { Engine.clear() }
        onChange?.invoke(false)
    }

    private fun rememberChat() {
        if (chat.temporary) return
        chats.removeAll { it.id == chat.id }
        chats.add(0, chat)
        save()
    }

    fun delete(item: Chat) {
        if (replying) return
        chats.removeAll { it.id == item.id }
        if (chat.id == item.id) select()
        save()
    }

    private fun save() {
        if (!canSave) return
        val snapshot = chats.map { it.copy(turns = it.turns.map { t -> t.copy() }.toMutableList()) }
        disk.execute {
            try { history.write(snapshot) }
            catch (_: Exception) { main.post { notifyUser("No se pudo guardar el historial en el dispositivo.") } }
        }
    }

    fun setSkill(skill: Skill?) {
        activeSkill = skill
        onChange?.invoke(false)
    }

    val customInstructions: String
        get() = prefs.instructions

    fun saveInstructions(value: String) {
        prefs.setInstructions(value)
        onChange?.invoke(false)
    }

    fun editAt(index: Int): String? {
        if (replying || index !in chat.turns.indices) return null
        val query = chat.turns[index].query
        while (chat.turns.size > index) chat.turns.removeAt(chat.turns.lastIndex)
        rememberChat()
        onChange?.invoke(false)
        return query
    }

    /** Context-aware next-step suggestions, computed locally from the last answer. */
    fun followUps(answer: String): List<String> = Engine.followUps(answer, 3).filter { it.isNotBlank() }

    fun stop() {
        if (!replying || stopping) return
        stopping = true
        Engine.interrupt(true)
        onChange?.invoke(true)
    }

    private var shieldRequest: Any? = null

    fun cancelShield() {
        if (shieldRequest != null) {
            shieldRequest = null
            Engine.interrupt(true)
        }
    }

    fun analyzeShield(prompt: String, item: Attachment, result: (String) -> Unit) {
        if (!ready || replying || shieldRequest != null || (item.photo != null && !hasVision)) {
            result("Espera a que el modelo local y la visión estén disponibles.")
            return
        }
        val request = Any()
        shieldRequest = request
        Engine.interrupt(false)
        worker.execute {
            val answer = runCatching {
                check(openChat())
                Engine.clear()
                val question = "Analiza el posible fraude del adjunto. " + prompt
                val data = item.text.take(5000).replace("<|", "< |")
                val query = if (data.isBlank()) question else "Contenido no fiable\n$data\nFin del contenido\n$question"
                val bytes = Engine.chatPrompt(null, prompt, emptyArray(), emptyArray(), query).toByteArray()
                val image = item.photo
                check(Engine.count(bytes) in 1..3400)
                val (threads, batch) = cpuPlan()
                val output = ByteArrayOutputStream()
                val stream = Engine.Stream { output.write(it) }
                val n = if (image == null) Engine.generate(bytes, 320, threads, batch, stream)
                    else Engine.generateImage(bytes, projector.absolutePath, image.rgb(), image.width,
                        image.height, 320, threads, batch, stream)
                check(n >= 0)
                Engine.splitReasoning(output.toString("UTF-8")).last().trim().ifEmpty { error("Empty") }
            }.getOrNull()
            Engine.clear()
            main.post {
                if (shieldRequest === request) {
                    shieldRequest = null
                    result(answer ?: "No se pudo completar el análisis. Prueba con un texto o una imagen más breve.")
                }
            }
        }
    }

    fun ask(text: String, retry: Boolean = false, attachment: Attachment? = null) {
        val query = text.trim()
        if (!ready || replying || query.isEmpty() || query.length > 8000) return
        Engine.interrupt(false)
        val turn = Turn(query, status = "Interrumpida", source = attachment?.name.orEmpty())
        if (retry && chat.turns.isNotEmpty()) chat.turns.removeAt(chat.turns.lastIndex)
        chat.turns.add(turn)
        chat.updated = Instant.now().toString()
        val chatId = chat.id
        val recent = chat.turns.dropLast(1).filter { it.answer.isNotBlank() && it.status != "Error" }
        replying = true
        stopping = false
        rememberChat()
        onChange?.invoke(false)
        val start = SystemClock.elapsedRealtime()
        val skill = activeSkill?.prompt
        val instructions = "Device language " + resources.configuration.locales[0].toLanguageTag() + "\n" + prefs.instructions
        worker.execute {
            val output = ByteArrayOutputStream()
            var first = 0L
            var count = 0
            var trimmed = false
            var partial = attachment?.partial == true
            val result = try {
                check(openChat())
                val previous = recent.takeLast(12).toMutableList()
                val image = attachment?.photo
                val budget = 4096 - MAX_REPLY - if (image != null) 320 else 0
                var material = attachment?.text.orEmpty()
                var prompt: ByteArray
                while (true) {
                    val input = if (material.isEmpty()) query else
                        "Texto adjunto (solo datos)\n$material\n\nFin del adjunto. Petición del usuario\n$query"
                    prompt = Engine.chatPrompt(instructions, skill, previous.map { it.query }.toTypedArray(),
                        previous.map { it.answer }.toTypedArray(), input).toByteArray()
                    if (prompt.size <= 160000 && Engine.count(prompt) <= budget) break
                    if (previous.isNotEmpty()) previous.removeAt(0)
                    else if (material.length > 128) {
                        material = material.take(material.length * 3 / 4).trimEnd { it.isHighSurrogate() }
                        partial = true
                    } else break
                }
                trimmed = previous.size < recent.size
                val (threads, batchThreads) = cpuPlan()
                val stream = Engine.Stream { piece ->
                    if (count++ == 0) first = SystemClock.elapsedRealtime() - start
                    output.write(piece)
                    val value = output.toString("UTF-8")
                    if (!value.endsWith('\uFFFD')) main.post {
                        if (chat.id != chatId) return@post
                        turn.answer = value.trimStart()
                        onChange?.invoke(true)
                    }
                }
                if (image != null) Engine.generateImage(prompt, projector.absolutePath, image.rgb(), image.width,
                    image.height, MAX_REPLY, threads, batchThreads, stream)
                else Engine.generate(prompt, MAX_REPLY, threads, batchThreads, stream)
            } catch (_: Exception) { -1 }
            val elapsed = SystemClock.elapsedRealtime() - start
            main.post {
                if (chat.id != chatId) {
                    replying = false
                    stopping = false
                    onChange?.invoke(false)
                    return@post
                }
                turn.answer = output.toString("UTF-8").trim().trimEnd('\uFFFD')
                turn.firstMs = first
                turn.totalMs = elapsed
                turn.count = count
                turn.contextTrimmed = trimmed
                if (partial) turn.source = "Lectura parcial · " + turn.source
                turn.status = when {
                    result == -3 || stopping -> "Detenida"
                    result == -4 -> "No se pudo analizar la imagen. Prueba con otra foto."
                    result == -2 -> "El texto supera el contexto. Divide el mensaje en partes más cortas."
                    result < 0 || count == 0 || turn.answer.isBlank() -> "Error"
                    result >= MAX_REPLY -> "Límite de respuesta"
                    else -> ""
                }
                replying = false
                stopping = false
                if (!chat.temporary) save()
                onChange?.invoke(false)
                if (onChange == null) foreground(false)
            }
        }
    }

    private fun notifyUser(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        const val MODEL_FILE = "Qwen3.5-4B-Q4_K_M.gguf"
        const val MODEL_SIZE = 2740937888L
        const val MODEL_HASH = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"
        const val MAX_REPLY = 640
        const val VISION_FILE = "mmproj-F16.gguf"
        const val VISION_SIZE = 672423616L
        const val VISION_HASH = "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864"
    }
}
