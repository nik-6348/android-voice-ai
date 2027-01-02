package com.nik.voiceassistant.security

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Hardware biometric / device-credential gate for sensitive local surfaces and actions:
 * - Viewing / playing back recorded calls in CallHistoryActivity
 * - Editing device PIN/pattern/API keys or lowering ActionGuard in Settings
 * - High-risk confirmation gates when initiated from an interactive UI
 *
 * Uses BIOMETRIC_STRONG | DEVICE_CREDENTIAL on API 30+ (and BIOMETRIC_WEAK | DEVICE_CREDENTIAL
 * fallback on API 28-29). If the user has NO device lockscreen/biometric configured at all,
 * it gracefully permits rather than soft-locking the user out of their own app.
 */
object BiometricGate {
    private const val TAG = "BiometricGate"

    private val allowedAuthenticators: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

    fun isDeviceSecured(context: Context): Boolean {
        val bm = BiometricManager.from(context.applicationContext)
        return when (bm.canAuthenticate(allowedAuthenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> false
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> false
            else -> false
        }
    }

    /**
     * Prompts the user with fingerprint / face / device PIN.
     * Invokes [onAuthorized] on authentication success (or immediately if biometric lock is disabled
     * in Safety & Privacy or the phone has no screen lock enrolled).
     * Invokes [onDenied] if the user cancels or fails authentication.
     */
    fun verify(
        activity: FragmentActivity,
        title: String,
        subtitle: String = "Verify it's you to continue",
        forcePrompt: Boolean = false,
        allowUnenrolled: Boolean = false,
        onAuthorized: () -> Unit,
        onDenied: (String) -> Unit = {}
    ) {
        if (!forcePrompt && !AgentPolicy.current.biometricLockSensitive) {
            onAuthorized()
            return
        }
        val bm = BiometricManager.from(activity)
        val status = bm.canAuthenticate(allowedAuthenticators)
        if (status != BiometricManager.BIOMETRIC_SUCCESS) {
            if (allowUnenrolled && (status == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED || status == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)) {
                Log.w(TAG, "No biometric/device lock enrolled (code=$status); permitting explicit fallback")
                onAuthorized()
            } else {
                Log.w(TAG, "Biometric/device lock unavailable or unenrolled (code=$status); denying access")
                onDenied("Set a device screen lock or biometric in Android Settings to access protected data.")
            }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onAuthorized()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onDenied(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // System UI displays retry hint; user can still retry or cancel
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(allowedAuthenticators)
            .build()

        prompt.authenticate(info)
    }
}
