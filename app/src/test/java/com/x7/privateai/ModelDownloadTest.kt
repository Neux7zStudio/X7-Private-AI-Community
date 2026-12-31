package com.x7.privateai

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val photos = ModelAsset.PHOTOS
    private val job = ModelDownload(photos)
    private val part get() = photos.partial(folder.root)
    private val installed get() = File(folder.root, photos.filename)

    private class Response(url: URL, val status: Int, val headers: Map<String, String>, val bytes: ByteArray = byteArrayOf()) :
        HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = headers[name]
        override fun getContentLengthLong() = headers["Content-Length"]?.toLong() ?: -1L
        override fun getInputStream() = ByteArrayInputStream(bytes)
    }

    @Test fun setupCountsBothFilesAndResumesWithoutLosingProgress() {
        val chat = ModelAsset.CHAT
        assertEquals(3413361504L, chat.downloadSize)
        assertEquals(chat.downloadSize, chat.remaining(folder.root))
        assertEquals(photos.size, photos.remaining(folder.root))
        part.writeBytes(ByteArray(64))
        chat.partial(folder.root).writeBytes(ByteArray(128))
        assertEquals(chat.downloadSize - 192, chat.remaining(folder.root))
        assertEquals(photos.size - 64, photos.remaining(folder.root))
        java.io.RandomAccessFile(installed, "rw").use { it.setLength(photos.size) }
        assertEquals(chat.size - 128, chat.remaining(folder.root))
        assertEquals(0L, photos.remaining(folder.root))
    }

    @Test fun redirectsCannotLeaveTheModelHosts() {
        for (host in listOf("https://hf.co.example.com/file", "http://cdn.hf.co/file", "https://a@cdn.hf.co/file")) {
            var requests = 0
            assertThrows(IllegalArgumentException::class.java) {
                job.install(folder.root, {
                    requests++
                    Response(it, 302, mapOf("Location" to host))
                }) {}
            }
            assertEquals(1, requests)
            assertFalse(part.exists())
        }
    }

    @Test fun badRangesCannotAppendOrOverwrite() {
        part.writeText("GGUF")
        installed.writeText("previous")
        for (code in listOf(200, 206, 416, 503)) {
            assertThrows(IOException::class.java) {
                job.install(folder.root, {
                    Response(it, code, mapOf("Content-Range" to "bytes 0-5/6"), byteArrayOf(1))
                }) {}
            }
            assertEquals("GGUF", part.readText())
            assertEquals("previous", installed.readText())
        }
    }

    @Test fun pausedRequestKeepsBytesAndRedirectKeepsOffset() {
        part.writeText("GGUF")
        val responses = mutableListOf<Response>()
        assertThrows(InterruptedIOException::class.java) {
            job.install(folder.root, { url ->
                val res = if (responses.isEmpty()) Response(url, 302, mapOf("Location" to "https://cdn.hf.co/model"))
                else Response(url, 206, mapOf("Content-Range" to "bytes 4-${photos.size - 1}/${photos.size}"), byteArrayOf(7))
                responses.add(res)
                res
            }) { job.paused = true }
        }
        assertEquals(listOf("bytes=4-", "bytes=4-"), responses.map { it.getRequestProperty("Range") })
        assertEquals(5L, part.length())
        assertFalse(installed.exists())
    }

    @Test fun wrongLengthCannotBeInstalled() {
        assertThrows(IOException::class.java) {
            job.install(folder.root, { Response(it, 200, mapOf("Content-Length" to "4"), "GGUF".toByteArray()) }) {}
        }
        assertFalse(installed.exists())
        assertFalse(part.exists())
    }

    @Test fun verifiedLocalProjectorCanResumeButCorruptOneIsDiscarded() {
        val source = File("../models", photos.filename)
        assumeTrue(source.isFile)
        source.copyTo(part)
        job.install(folder.root, { error("Unexpected network request") }) {}
        assertEquals(photos.size, installed.length())
        installed.copyTo(part)
        java.io.RandomAccessFile(part, "rw").use { it.write(0) }
        assertThrows(ModelDownload.InvalidFile::class.java) {
            job.install(folder.root, { error("Unexpected network request") }) {}
        }
        assertFalse(part.exists())
        assertEquals(photos.size, installed.length())
    }

    @Test fun verifiedChatResumesFromTheExactByteBeforeInstallation() {
        val chat = ModelAsset.CHAT
        val source = File("../models", chat.filename)
        assumeTrue(source.isFile)
        val saved = chat.partial(folder.root)
        source.copyTo(saved)
        val offset = chat.size - 4096L
        java.io.RandomAccessFile(saved, "rw").use { it.setLength(offset) }
        val tail = ByteArray(4096)
        java.io.RandomAccessFile(source, "r").use { it.seek(offset); it.readFully(tail) }
        lateinit var request: Response
        var progress = -1
        ModelDownload(chat).install(folder.root, { url ->
            request = Response(url, 206, mapOf("Content-Range" to "bytes $offset-${chat.size - 1}/${chat.size}"), tail)
            request
        }) { progress = it }
        assertEquals("bytes=$offset-", request.getRequestProperty("Range"))
        assertEquals(100, progress)
        assertFalse(saved.exists())
        assertEquals(chat.size, File(folder.root, chat.filename).length())
    }
}
