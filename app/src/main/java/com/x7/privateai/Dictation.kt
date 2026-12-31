package com.x7.privateai

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.File

class Dictation(context: Context, private val changed: () -> Unit,
                private val complete: (String?, String?) -> Unit) {
    companion object {
        private const val NAME = "ggml-tiny-q5_1.bin"
        private const val SIZE = 32152673L
        fun hasModel(app: Context) = File(app.noBackupFilesDir, NAME).length() == SIZE

        fun prepareModel(app: Context): File {
            val model = File(app.noBackupFilesDir, NAME)
            if (!hasModel(app)) {
                val temp = File.createTempFile("whisper", ".tmp", app.noBackupFilesDir)
                try {
                    app.assets.open(NAME).use { source -> temp.outputStream().use { source.copyTo(it) } }
                    check(temp.length() == SIZE && temp.renameTo(model))
                } finally { temp.delete() }
            }
            return model
        }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var epoch = 0
    @Volatile private var capture = false
    @Volatile private var discarded = false
    var busy = false
        private set
    var recording = false
        private set
    var seconds = 0
        private set

    private external fun transcribe(path: String, input: ShortArray, count: Int, preferred: String): ByteArray?

    @Synchronized
    fun recognize(input: ShortArray, count: Int): String {
        System.loadLibrary("x7voice")
        val model = prepareModel(app)
        val lang = app.resources.configuration.locales[0].language
        val result = checkNotNull(transcribe(model.absolutePath, input, count, lang))
        return String(result, Charsets.UTF_8).trim()
    }

    fun start() {
        if (busy || app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val id = ++epoch
        seconds = 0
        busy = true
        capture = true
        recording = true
        discarded = false
        changed()
        Thread {
            val input = ShortArray(16000 * 30)
            var error = "No se pudo usar el micrófono."
            var value: String? = null
            try {
                val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                check(minimum > 0)
                val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(8192, minimum * 2))
                var count = 0
                try {
                    check(recorder.state == AudioRecord.STATE_INITIALIZED)
                    if (capture) recorder.startRecording()
                    while (capture && count < input.size) {
                        val n = recorder.read(input, count, minOf(1600, input.size - count))
                        check(n > 0)
                        val before = count / 16000
                        count += n
                        val now = count / 16000
                        if (before != now) main.post {
                            if (id == epoch && recording) { seconds = now; changed() }
                        }
                    }
                } finally {
                    recorder.release()
                }
                main.post { if (id == epoch) { recording = false; changed() } }
                if (!discarded) {
                    error = "No se pudo transcribir el dictado local."
                    value = recognize(input, count)
                    if (value.isBlank()) error = "No se ha detectado voz. Prueba de nuevo."
                }
            } catch (_: Exception) {
                value = null
            } catch (_: LinkageError) {
                error = "El motor de voz no está disponible en este dispositivo."
            } finally {
                input.fill(0)
                main.post {
                    busy = false
                    recording = false
                    changed()
                    if (epoch == id && !discarded) {
                        if (value.isNullOrBlank()) complete(null, error) else complete(value, null)
                    }
                }
            }
        }.start()
    }

    fun finish() {
        capture = false
        recording = false
        changed()
    }

    fun cancel() {
        if (!busy) return
        discarded = true
        capture = false
        recording = false
        ++epoch
        changed()
    }
}
