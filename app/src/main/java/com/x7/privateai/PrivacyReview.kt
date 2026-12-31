package com.x7.privateai

import java.text.Normalizer

object PrivacyReview {
    private external fun mask(input: ByteArray, terms: ByteArray, output: ByteArray): Int

    fun prepare(text: String, terms: String): String? {
        if (text.isBlank() || text.length > 65536 || terms.length > 8192) return null
        val input = Normalizer.normalize(text, Normalizer.Form.NFC).toByteArray()
        val marks = Normalizer.normalize(terms, Normalizer.Form.NFC).toByteArray()
        val output = ByteArray(65536)
        return try {
            System.loadLibrary("x7privacy")
            val size = mask(input, marks, output)
            if (size < 0) null else String(output, 0, size, Charsets.UTF_8)
        } catch (_: LinkageError) {
            null
        } finally {
            input.fill(0)
            marks.fill(0)
            output.fill(0)
        }
    }
}
