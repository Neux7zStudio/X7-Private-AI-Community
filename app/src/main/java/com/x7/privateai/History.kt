package com.x7.privateai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Turn(val query: String, var answer: String = "", var count: Int = 0,
                var firstMs: Long = 0, var totalMs: Long = 0, var status: String = "",
                var contextTrimmed: Boolean = false, var source: String = "") {
    val speed get() = if (count > 1 && totalMs > firstMs)
        (count - 1) * 1000.0 / (totalMs - firstMs) else 0.0
}

data class Chat(val id: String = UUID.randomUUID().toString(),
                var updated: String = Instant.now().toString(),
                val turns: MutableList<Turn> = mutableListOf(), val temporary: Boolean = false) {
    val title get() = turns.firstOrNull()?.query?.lineSequence()?.firstOrNull()?.take(85) ?: "Nuevo chat"
}

class History(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "chats.bin"))
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "x7-private-history"
        (store.getKey(alias, null) as? SecretKey) ?: run {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generator.generateKey()
        }
    }

    fun read(): List<Chat> {
        if (!file.baseFile.exists()) return emptyList()
        val payload = file.readFully()
        require(payload.size in 28..32_000_000)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload, 0, 12))
        val data = JSONArray(String(cipher.doFinal(payload, 12, payload.size - 12), Charsets.UTF_8))
        return List(data.length()) { i ->
            val x = data.getJSONObject(i)
            val turns = x.getJSONArray("turns")
            Chat(x.getString("id"), x.getString("updated"), MutableList(turns.length()) { j ->
                val t = turns.getJSONObject(j)
                Turn(t.getString("query"), t.optString("answer"), t.optInt("count"),
                    t.optLong("first"), t.optLong("total"), t.optString("status"),
                    t.optBoolean("trimmed"), t.optString("source"))
            })
        }
    }

    fun write(chats: List<Chat>) {
        require(chats.none { it.temporary })
        if (chats.isEmpty()) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        val items = JSONArray()
        for (chat in chats) {
            val turns = JSONArray()
            for (turn in chat.turns) {
                turns.put(JSONObject().put("query", turn.query).put("answer", turn.answer)
                    .put("count", turn.count).put("first", turn.firstMs)
                    .put("total", turn.totalMs).put("status", turn.status)
                    .put("trimmed", turn.contextTrimmed).put("source", turn.source))
            }
            items.put(JSONObject().put("id", chat.id).put("updated", chat.updated).put("turns", turns))
        }
        val plain = items.toString().toByteArray()
        require(plain.size <= 31_999_972)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(plain)
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
