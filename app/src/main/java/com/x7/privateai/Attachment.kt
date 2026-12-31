package com.x7.privateai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale

private const val MAX_BYTES = 16 * 1024 * 1024
private const val MAX_CHARS = 6000

data class Attachment(val name: String, val text: String = "", val photo: Bitmap? = null,
                      val partial: Boolean = false, val transcript: Boolean = false) {
    val question get() = if (photo != null) "Describe esta imagen." else "Resume el texto adjunto."
    val detail get() = when {
        photo != null -> "Imagen · " + (if (partial) "solo la primera página" else "en el dispositivo")
        else -> "${text.length} caracteres" + if (partial) " · lectura parcial" else " · texto"
    }

    companion object {
        fun document(name: String, value: String, partial: Boolean = false): Attachment {
            require(!value.take(MAX_CHARS).contains('\u0000'))
            val text = value.take(MAX_CHARS).trim().trimEnd { it.isHighSurrogate() }
            require(text.isNotBlank())
            return Attachment(name, text, partial = partial || value.length > MAX_CHARS)
        }

        fun read(context: Context, uri: Uri, audio: ((ByteArray) -> Attachment)? = null): Attachment {
            require(uri.scheme == "content" && uri.authority != null)
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty().filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
                .take(100).ifBlank { "Adjunto" }
            val mime = resolver.getType(uri).orEmpty()
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(32768)
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    require(out.size() + count <= MAX_BYTES)
                    out.write(buf, 0, count)
                }
                out.toByteArray()
            }
            return when {
                audio != null && (mime.startsWith("audio/") || mime == "application/ogg" ||
                    ext in setOf("m4a","aac","wav","mp3","ogg","opus","flac","amr","3gp","oga")) ->
                    try { audio(bytes) } finally { bytes.fill(0) }
                mime == "application/pdf" || ext == "pdf" -> pdf(context, name, bytes, if (audio == null) 768 else 1800)
                mime.startsWith("image/") || ext in setOf("jpg","jpeg","png","heic","webp","avif") -> {
                    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                    val photo = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        require(w.toLong() * h in 1..80_000_000L && maxOf(w,h) <= 64L * minOf(w,h))
                        val scale = minOf(1.0, (if (audio == null) 768.0 else 1800.0) / maxOf(w, h))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                    Attachment(name, photo = photo)
                }
                mime.startsWith("text/") || mime == "application/json" || ext in setOf("md","txt","csv","json","log","tsv") -> {
                    val value = String(bytes, 0, minOf(bytes.size, MAX_CHARS * 4 + 8), Charsets.UTF_8)
                    require(!value.take(MAX_CHARS).contains('\uFFFD'))
                    document(name, value.removePrefix("\uFEFF"))
                }
                else -> throw IllegalArgumentException()
            }
        }

        private fun pdf(context: Context, name: String, bytes: ByteArray, edge: Int): Attachment {
            val file = File.createTempFile("x7-", ".pdf", context.cacheDir)
            try {
                file.writeBytes(bytes)
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    file.delete()
                    PdfRenderer(fd).use { pdf ->
                        val text = StringBuilder()
                        var pages = 0
                        var missed = false
                        if (Build.VERSION.SDK_INT >= 35) {
                            while (pages < minOf(12, pdf.pageCount) && text.length <= MAX_CHARS) {
                                pdf.openPage(pages++).use { page ->
                                    val before = text.length
                                    for (line in page.textContents) {
                                        if (text.length > MAX_CHARS) break
                                        if (line.text.isNotBlank()) text.appendLine(line.text.take(MAX_CHARS + 1))
                                    }
                                    if (text.length == before) missed = true
                                }
                            }
                        }
                        if (text.isNotBlank()) return document(name, text.toString(), missed || pages < pdf.pageCount)
                        pdf.openPage(0).use { page ->
                            val scale = edge.toDouble() / maxOf(page.width, page.height)
                            val image = Bitmap.createBitmap((page.width*scale).toInt(), (page.height*scale).toInt(), Bitmap.Config.ARGB_8888)
                            image.eraseColor(Color.WHITE)
                            page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            return Attachment(name, photo = image, partial = true)
                        }
                    }
                }
            } finally { file.delete() }
        }
    }
}

fun Bitmap.rgb(): ByteArray {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    val result = ByteArray(pixels.size * 3)
    var i = 0
    for (p in pixels) {
        val a = Color.alpha(p)
        result[i++] = (Color.red(p) * a / 255 + 255 - a).toByte()
        result[i++] = (Color.green(p) * a / 255 + 255 - a).toByte()
        result[i++] = (Color.blue(p) * a / 255 + 255 - a).toByte()
    }
    return result
}
