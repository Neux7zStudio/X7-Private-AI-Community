package com.x7.privateai

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

class AppAccess(private val activity: Activity) {
    private val settings = activity.getSharedPreferences("access", Context.MODE_PRIVATE)
    val enabled get() = settings.getBoolean("locked", false)
    var locked = enabled
        private set
    private var request: CancellationSignal? = null

    fun close() {
        request?.cancel()
        request = null
        locked = enabled
    }

    @Suppress("DEPRECATION")
    fun authenticate(change: Boolean?, result: (String?) -> Unit) {
        if (request != null) return
        if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            result("Configura el bloqueo de pantalla en Android para usar esta función.")
            return
        }
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(when (change) {
                true -> "Activar bloqueo de X7"
                false -> "Desactivar bloqueo de X7"
                null -> "Desbloquear X7"
            })
            .setSubtitle("Confirma tu identidad en este dispositivo.")
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else builder.setDeviceCredentialAllowed(true)
        val signal = CancellationSignal()
        request = signal
        try {
            builder.build().authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(auth: BiometricPrompt.AuthenticationResult) {
                    if (request !== signal || activity.isFinishing || activity.isDestroyed) return
                    request = null
                    if (change != null && !settings.edit().putBoolean("locked", change).commit()) {
                        result("No se pudo guardar el cambio. Inténtalo de nuevo.")
                        return
                    }
                    locked = false
                    result(null)
                }

                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (request !== signal) return
                    request = null
                    result("No se confirmó tu identidad. Puedes volver a intentarlo.")
                }
            })
        } catch (_: RuntimeException) {
            request = null
            result("No se pudo iniciar la autenticación del sistema.")
        }
    }
}
