package com.x7.privateai

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ShieldTest {
    private val shield = Shield(File("src/main/assets/shield.json").readText())

    @Test fun ordinaryMessageDoesNotGetAnAlarm() {
        val result = shield.analyze("Te veo a las cinco en casa")
        assertTrue(result.reasons.isEmpty())
        assertFalse(result.high)
        assertTrue(result.advice.contains("no garantiza"))
    }

    @Test fun identifiesSocialPressureAndSecrets() {
        val result = shield.analyze("¡URGENTE! Envía tu código de verificación ahora https://bit.ly/ejemplo")
        assertTrue(result.high)
        assertTrue(result.reasons.size >= 3)
        assertEquals(listOf("bit.ly"), result.domains)
        assertTrue(shield.analyze("Enter your password now").high)
        assertFalse(shield.analyze("No compartas tu contraseña.").high)
    }

    @Test fun recognizesPrecautionsWithoutSuppressingOtherRequests() {
        for (text in listOf("Never share this code with anyone.", "Do not give your password to anyone.",
            "No compartas tu código de verificación con nadie.", "Nunca envíes tu contraseña.")) {
            assertTrue(text, shield.analyze(text).reasons.isEmpty())
        }
        for (text in listOf("Never share this code. Send me your password.",
                "No compartas tu código con nadie. Envíame tu clave.",
                "No des tu PIN. https://banco.example@destino.example/",
                "Share your verification code", "Dime tu código de acceso")) {
            assertTrue(text, shield.analyze(text).high)
        }
    }

    @Test fun combinesImpersonationCluesInEitherOrder() {
        for (text in listOf("Mamá, se me ha roto el móvil. ¿Me mandas 500 euros a esta cuenta?",
            "Hola mamá, se me derrotó el móvil, me mandas 500 euros a esta cuenta, me hace mucha falta.",
            "Papá, he cambiado de número. ¿Me haces un Bizum?",
            "Can you send money to my account? Mum, I broke my phone.",
            "Hola mamá. Se me ha roto el móvil. Necesito que me mandes quinientos euros.")) {
            val result = shield.analyze(text)
            assertTrue(text, result.high)
            assertTrue(result.advice.contains("guardado"))
        }
        for (text in listOf("Mamá, se me ha roto el móvil. Llámame mañana.",
            "Hice una transferencia. Gracias mamá.", "Mum, I broke my phone, see you at 5.")) {
            assertFalse(text, shield.analyze(text).high)
        }
    }

    @Test fun showsOnlyTheDestinationNotTheQueryOrCredentials() {
        val result = shield.analyze("https://banco.example@destino.example/path?user=ficticio")
        assertTrue(result.high)
        assertEquals(listOf("destino.example"), result.domains)
        assertFalse(result.toString().contains("ficticio"))
        assertFalse(result.toString().contains("banco.example"))
    }

    @Test fun checksHostsWithoutOpeningLinks() {
        assertTrue(shield.analyze("https://example.org/a", true).reasons.isEmpty())
        assertTrue(shield.analyze("example.org", true).reasons.isEmpty())
        assertEquals(listOf("source.example"), shield.analyze("source.example/?to=https://other.example").domains)
        assertTrue(shield.analyze("https://bit.ly.example.org", true).reasons.isEmpty())
        for (link in listOf("https://xn--ejemplo.com", "https://t.co/x", "http://example.org",
            "https://example.org:90000", "https://example.org\\@test.invalid", "https://e\u200Bxample.org",
            "file:///tmp/archivo", "http://[::1]/", "https://192.0.2.3", "no es un enlace")) {
            assertTrue(link, shield.analyze(link, true).reasons.isNotEmpty())
        }
    }

    @Test fun noSilentSuccessForInvalidOrPartialInput() {
        for (s in listOf(" ","x".repeat(12001))) assertThrows(IllegalArgumentException::class.java) { shield.analyze(s) }
        val lots = (1..80).joinToString(" ") { "https://example$it.org" }
        assertEquals(32, shield.analyze(lots).domains.size)
        assertTrue(shield.analyze(lots).reasons.any { "parcial" in it })
        assertEquals(4, shield.incidents.size)
    }

    @Test fun rejectsUnverifiableModelClaims() {
        for (text in listOf("El sistema ha bloqueado la ejecución del código.", "Esta dirección es **segura**.",
            "La alerta se ha eliminado.", "Your phone is clean.", "Visita https://example.invalid")) {
            assertTrue(shield.opinion(text).startsWith("He descartado"))
        }
        val safe = "Confirma el mensaje con la entidad desde su app oficial."
        assertEquals(safe, shield.opinion(safe))
    }

    @Test fun preservesQrResultsWhenOcrIsNoisyOrUnavailable() {
        val codes = listOf("https://banco.example@destino.example/")
        val result = ImageReading.from(codes, "[ml\n[n]\n[al")
        assertEquals(codes, result.codes)
        assertTrue(result.text.isEmpty())
        assertTrue(ImageReading.from(codes, null).partial)
        val warning = "No\ncompartas tu PIN"
        assertEquals(warning, ImageReading.from(codes, warning).text)
        assertEquals("50 €", ImageReading.from(codes, "50 €").text)
        val full = ImageReading.from(codes, "a".repeat(5999) + "\uD83C\uDF10")
        assertTrue(full.partial)
        assertEquals(5999, full.text.length)
    }

    @Test fun scansGeneratedQRWithoutVisitingIt() {
        val payload = "https://bit.ly/ejemplo"
        val pixels = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 448, 448)
        val data = IntArray(448*448) { if (pixels[it % 448, it / 448]) 0 else 0xffffff }
        val codes = Shield.readQR(data, 448, 448)
        assertEquals(listOf(payload), codes)
        assertTrue(shield.analyze(codes.first()).reasons.isNotEmpty())
        assertTrue(Shield.readQR(IntArray(10000), 100, 100).isEmpty())
    }
}
