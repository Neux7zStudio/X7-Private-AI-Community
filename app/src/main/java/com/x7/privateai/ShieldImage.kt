package com.x7.privateai

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

data class ImageReading(val codes: List<String>, val text: String, val partial: Boolean) {
    companion object {
        fun from(codes: List<String>, recognized: String?): ImageReading {
            val text = recognized.orEmpty().take(6000).trimEnd { it.isHighSurrogate() }
            val noise = codes.isNotEmpty() && !Regex("\\p{L}{3}|\\p{N}|@").containsMatchIn(text)
            return ImageReading(codes, if (noise) "" else text, recognized == null || recognized.length > 6000)
        }
    }
}

fun readShieldImage(context: Context, image: Bitmap): ImageReading {
    val pixels = IntArray(image.width * image.height)
    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
    val codes = Shield.readQR(pixels, image.width, image.height)
    val text = try {
        val root = File(context.noBackupFilesDir, "ocr-070")
        val dir = File(root, "tessdata")
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
        for (language in listOf("spa", "eng")) {
            val file = File(dir, "$language.traineddata")
            if (!file.isFile) {
                val temp = File.createTempFile(language, ".tmp", dir)
                try {
                    context.assets.open("tessdata/" + file.name).use { input ->
                        temp.outputStream().use { input.copyTo(it) }
                    }
                    check(temp.renameTo(file) || file.isFile)
                } finally { temp.delete() }
            }
        }
        val engine = TessBaseAPI()
        try {
            val english = context.resources.configuration.locales[0].language == "en"
            check(engine.init(root.absolutePath, if (english) "eng+spa" else "spa+eng"))
            engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
            engine.setImage(image)
            engine.getUTF8Text().orEmpty().trim()
        } finally { engine.recycle() }
    } catch (_: Exception) { null } catch (_: LinkageError) { null }
    return ImageReading.from(codes, text)
}
