package com.x7.privateai

import android.app.Service
import android.content.Intent
import android.os.*
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors

data class Trial(
    val gpu: Boolean, val threads: Int, val batch: Int, val first: Double,
    val speed: Double, val correct: Int, val layers: Int, val score: Double
) {
    val valid get() = score.isFinite() && score > 0 && speed.isFinite() && speed > 0 &&
        first.isFinite() && first > 0 && correct in 28..34 && gpu == (layers > 0) &&
        threads in 1..4 && batch in 1..8

    fun json() = JSONObject().put("gpu", gpu).put("threads", threads).put("batch", batch)
        .put("firstMs", first).put("tokensPerSecond", speed).put("correct", correct)
        .put("layers", layers).put("scoreMs", score)

    companion object {
        fun read(o: JSONObject) = Trial(o.getBoolean("gpu"), o.getInt("threads"), o.getInt("batch"),
            o.getDouble("firstMs"), o.getDouble("tokensPerSecond"), o.getInt("correct"),
            o.getInt("layers"), o.getDouble("scoreMs"))
    }
}

data class Calibration(
    val graphics: String = "", val neural: String = "", val trials: List<Trial> = emptyList(),
    val note: String = "", val allowGpu: Boolean = true, val date: String = Instant.now().toString()
) {
    val best get() = trials.filter { it.valid && (!it.gpu || allowGpu) }.minByOrNull { it.score }

    fun json() = JSONObject().put("key", key).put("graphics", graphics).put("neural", neural)
        .put("trials", JSONArray(trials.map { it.json() })).put("note", note)
        .put("allowGpu", allowGpu).put("date", date).toString()

    companion object {
        private val key get() = "${BuildConfig.VERSION_CODE}|${Build.FINGERPRINT}|${PrivateApp.MODEL_HASH}|3"
        fun read(data: String): Calibration {
            val obj = JSONObject(data)
            require(obj.getString("key") == key)
            val a = obj.getJSONArray("trials")
            require(a.length() <= 3)
            return Calibration(obj.getString("graphics"), obj.getString("neural"),
                List(a.length()) { Trial.read(a.getJSONObject(it)) }, obj.getString("note"),
                obj.getBoolean("allowGpu"), obj.getString("date"))
        }
    }
}

class CalibrationService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private var started = false
    private val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (!started && message.replyTo != null) {
            started = true
            val reply = message.replyTo
            worker.execute {
                runCatching { runTrials(reply) }.onFailure {
                    runCatching { send(reply, "done", Calibration(note = "Prueba incompleta. Se utiliza la CPU.")) }
                }
            }
        }
        true
    })

    override fun onBind(intent: Intent) = receiver.binder

    override fun onDestroy() {
        super.onDestroy()
        if (android.app.Application.getProcessName() == "$packageName:calibration") Process.killProcess(Process.myPid())
    }

    private fun send(reply: Messenger, stage: String, data: Calibration) {
        reply.send(Message.obtain().apply {
            this.data = Bundle().apply {
                putString("stage", stage)
                putString("calibration", data.json())
            }
        })
    }

    private fun runTrials(reply: Messenger) {
        val path = File(noBackupFilesDir, PrivateApp.MODEL_FILE).absolutePath
        val power = getSystemService(PowerManager::class.java)
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1,8)
        val plans = listOf(minOf(2,cores) to minOf(4,cores), minOf(4,cores) to cores).distinct()
        val trials = mutableListOf<Trial>()
        var data = Calibration(trials = trials)
        fun measure(gpu: Boolean, threads: Int, batch: Int) {
            if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE ||
                power.isPowerSaveMode) {
                Engine.close()
                send(reply, "done", data.copy(note = "Prueba pausada por temperatura o ahorro de batería."))
                throw InterruptedException()
            }
            val stage = if (gpu) "Probando la GPU con Vulkan…" else "Probando la CPU con $threads hilos…"
            send(reply, stage, data)
            val result = if (Engine.open(path, gpu)) Engine.measure(threads, batch) else DoubleArray(5)
            val trial = Trial(gpu, threads, batch, result[0], result[1], result[2].toInt(), result[3].toInt(), result[4])
            trials.add(trial)
            Log.i("X7Bench", trial.json().toString())
        }
        try {
            for ((threads, batch) in plans) measure(false, threads, batch)
            Engine.close()
            send(reply, "Comprobando los aceleradores neuronales…", data)
            data = data.copy(neural = Engine.neural())
            Log.i("X7Bench", "NNAPI " + data.neural.replace('\n', ' '))
            send(reply, "Detectando la GPU…", data)
            data = data.copy(graphics = Engine.gpu())
            if (data.graphics.isNotBlank()) measure(true, minOf(4,cores), cores)
            Engine.close()
            send(reply, "done", data)
        } catch (_: InterruptedException) {
            return
        } finally {
            Engine.close()
        }
    }
}
