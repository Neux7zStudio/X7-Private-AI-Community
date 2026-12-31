package com.x7.privateai

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

data class ShieldResult(val domains: List<String>, val reasons: List<String>, val high: Boolean,
                        private val targetedAdvice: String? = null) {
    val title get() = when {
        high -> "Riesgo alto"
        reasons.isNotEmpty() -> "Conviene revisarlo"
        else -> "Sin señales claras"
    }
    val advice get() = targetedAdvice ?: when {
        high -> "Evita responder o abrir enlaces. Contacta con la entidad desde su app oficial o por un canal conocido."
        reasons.isNotEmpty() -> "Verifica el remitente por otra vía antes de actuar. Evita compartir claves o datos de pago."
        else -> "Esto no garantiza que sea seguro. Comprueba el origen antes de continuar."
    }
}

class Shield(data: String) {
    private val config = JSONObject(data)
    private val links = Regex(config.getString("link"))
    private val shorteners = config.getJSONArray("shorteners").let { a -> List(a.length()) { a.getString(it) } }
    private val warning = Regex(config.getString("warning"))
    private val phone = Regex(config.getString("contactChange"))
    private val mention = Regex(config.getJSONObject("moneyMention").getString("pattern"))
    private val money = Regex(config.getString("moneyRequest"))
    private val familyPayment = Regex(config.getString("familyPayment"))
    private val family = Regex(config.getString("family"))
    private val signals = config.getJSONArray("signals").let { a ->
        List(a.length()) { i ->
            val rule = a.getJSONObject(i)
            Triple(Regex(rule.getString("pattern")), rule.getInt("weight"), rule.getString("label"))
        }
    }
    val incidents = config.getJSONArray("incidents").let { a ->
        List(a.length()) { i ->
            val item = a.getJSONObject(i)
            val steps = item.getJSONArray("steps")
            item.getString("title") to List(steps.length()) { steps.getString(it) }
        }
    }
    val prompt: String = config.getString("prompt")
    private val unsafeClaims = Regex(config.getString("unsafeClaims"))

    fun opinion(value: String): String {
        val plain = value.replace("**", "").replace('`', ' ').trim()
        val words = Normalizer.normalize(plain.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ")
        return if (unsafeClaims.containsMatchIn(words)) config.getString("discarded") else plain
    }

    fun analyze(value: String, linkOnly: Boolean = false): ShieldResult {
        require(value.isNotBlank() && value.length <= 12000)
        val reasons = linkedSetOf<String>()
        val domains = linkedSetOf<String>()
        var score = 0
        fun flag(points: Int, reason: String) {
            if (reasons.add(reason)) score += points
        }
        val invisible = Regex("[\u200B-\u200F\u202A-\u202E\u2060-\u2069\uFEFF]")
        if (invisible.containsMatchIn(value)) flag(1, "Contiene caracteres invisibles o de dirección de texto.")
        val text = value.replace(invisible, "").lowercase(Locale.ROOT).trim()
        val words = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        val message = words.replace(Regex("\\s+"), " ")
        val requests = warning.replace(message, " . ")
        for ((regex, weight, label) in signals) if (regex.containsMatchIn(requests)) flag(weight, label)
        val phoneChange = phone.containsMatchIn(message)
        val payment = money.containsMatchIn(message)
        val impersonation = payment && family.containsMatchIn(message) &&
            (phoneChange || familyPayment.containsMatchIn(message))
        if (impersonation) flag(3, config.getString("impersonation"))
        else {
            if (phoneChange) flag(1, config.getString("phoneProblem"))
            if (payment) flag(1, config.getString("requestMoneyLabel"))
            else if (mention.containsMatchIn(message)) flag(1, config.getJSONObject("moneyMention").getString("label"))
        }
        val matches = links.findAll(text).take(33).toList()
        if (linkOnly && (matches.size != 1 || matches[0].value != text))
            flag(1, "No se reconoce un único enlace web completo. Revisa lo que has pegado.")
        if (matches.size > 32) flag(1, "Lectura parcial. Solo se han revisado los primeros 32 enlaces.")
        for (match in matches.take(32)) {
            val link = match.value.trimEnd('.', ',', ';', '!', ')', '}')
            if (link.startsWith("http://")) flag(1, "El enlace usa HTTP sin cifrado.")
            val start = when {
                link.startsWith("https://") -> 8
                link.startsWith("http://") -> 7
                else -> 0
            }
            val authority = link.drop(start).takeWhile { it !in "/?#" }
            if ('@' in authority) flag(3, "El enlace contiene un usuario antes de @ que puede ocultar el destino.")
            val hostPort = authority.substringAfterLast('@')
            val host = hostPort.substringBefore(':').trimEnd('.')
            if (hostPort.startsWith("[") || host.matches(Regex("[0-9.]+"))) {
                flag(2, "Usa una dirección numérica en lugar de un dominio reconocible.")
                continue
            }
            if (host.any { it.code > 127 } || host.split('.').any { it.startsWith("xn--") })
                flag(1, "Dominio internacionalizado. Comprueba que las letras no imiten otro nombre.")
            if (host.length !in 3..253 || '.' !in host || host.split('.').any {
                it.length !in 1..63 || it.startsWith('-') || it.endsWith('-') || !it.matches(Regex("[a-z0-9-]+"))
            } || '\\' in link || (':' in hostPort && hostPort.substringAfter(':').toIntOrNull() !in 1..65535)) {
                flag(1, "Hay un destino ambiguo. Comprueba la dirección en la app oficial.")
                continue
            }
            domains.add(host)
            if (shorteners.any { host == it || host.endsWith(".$it") })
                flag(1, "Un enlace acortado oculta el destino final.")
        }
        if (matches.isNotEmpty() && score > 0) score++
        return ShieldResult(domains.toList(), reasons.toList(), score >= 3,
            if (impersonation) config.getString("verifyFamily") else null)
    }

    companion object {
        fun readQR(pixels: IntArray, width: Int, height: Int): List<String> {
            val source = RGBLuminanceSource(width, height, pixels)
            val reader = QRCodeMultiReader()
            return try {
                reader.decodeMultiple(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true))
                    .map { it.text }.filter { it.isNotBlank() }.distinct().take(8)
            } catch (_: com.google.zxing.NotFoundException) { emptyList() }
        }
    }
}
