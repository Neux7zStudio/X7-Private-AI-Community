package com.x7.privateai

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class ModelAsset(val filename: String, val size: Long, val hash: String, val label: String) {
    CHAT(PrivateApp.MODEL_FILE, PrivateApp.MODEL_SIZE, PrivateApp.MODEL_HASH, "2,74 GB"),
    PHOTOS(PrivateApp.VISION_FILE, PrivateApp.VISION_SIZE, PrivateApp.VISION_HASH, "672 MB");

    fun partial(folder: File) = File(folder, "$filename.part")

    fun saved(folder: File): Long {
        if (File(folder, filename).length() == size) return size
        return partial(folder).length().takeIf { it in 0..size } ?: 0L
    }

    val downloadSize get() = if (this == CHAT) size + PHOTOS.size else size
    val downloadLabel get() = if (this == CHAT) "3,41 GB" else label
    fun remaining(folder: File) = downloadSize - saved(folder) - if (this == CHAT) PHOTOS.saved(folder) else 0L
}

class ModelDownload(val asset: ModelAsset, val request: ModelAsset = asset) {
    @Volatile var paused = false
    class NoSpace : IOException()
    class InvalidFile : IOException()

    private fun connect(offset: Long, open: (URL) -> HttpURLConnection): HttpURLConnection {
        var url = URL("https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/" + asset.filename)
        repeat(5) {
            if (paused) throw InterruptedIOException()
            val host = url.host.lowercase()
            require(url.protocol == "https" && url.userInfo == null && url.port in listOf(-1, 443) &&
                (host == "huggingface.co" || host.endsWith(".hf.co") || host.endsWith(".huggingface.co")))
            val connection = open(url)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15000
                connection.readTimeout = 20000
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Range", "bytes=$offset-")
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> url = URL(url, requireNotNull(connection.getHeaderField("Location")))
                    206 -> {
                        val expected = "bytes $offset-${asset.size - 1}/${asset.size}"
                        if (connection.getHeaderField("Content-Range") != expected) throw IOException()
                        return connection
                    }
                    200 -> if (offset == 0L) return connection else throw IOException()
                    else -> throw IOException()
                }
            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
            connection.disconnect()
        }
        throw IOException()
    }

    fun install(folder: File, open: (URL) -> HttpURLConnection, progress: (Int) -> Unit) {
        val file = asset.partial(folder)
        if (file.length() > asset.size) check(file.delete())
        var count = file.length()
        val buffer = ByteArray(256 * 1024)
        val hash = MessageDigest.getInstance("SHA-256")
        if (count > 0) file.inputStream().use { input ->
            while (true) {
                if (paused) throw InterruptedIOException()
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        if (count < asset.size) {
            val connection = connect(count, open)
            try {
                val length = connection.contentLengthLong
                if (length >= 0 && length != asset.size - count) throw IOException()
                connection.inputStream.use { input ->
                    java.io.FileOutputStream(file, true).use { output ->
                        var last = -1
                        try {
                            while (true) {
                                if (paused) throw InterruptedIOException()
                                val n = input.read(buffer)
                                if (n < 0) break
                                if (n > asset.size - count) throw IOException()
                                output.write(buffer, 0, n)
                                hash.update(buffer, 0, n)
                                count += n
                                val percent = (100 * count / asset.size).toInt()
                                if (percent != last) {
                                    last = percent
                                    progress(percent)
                                }
                            }
                        } finally { output.fd.sync() }
                    }
                }
            } finally { connection.disconnect() }
        }
        if (paused) throw InterruptedIOException()
        if (count != asset.size) throw IOException()
        if (hash.digest().joinToString("") { "%02x".format(it) } != asset.hash) {
            file.delete()
            throw InvalidFile()
        }
        check(file.renameTo(File(folder, asset.filename)))
    }
}
