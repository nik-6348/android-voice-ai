package com.nik.voiceassistant.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic
import java.net.URLEncoder

/**
 * Opens a WhatsApp 1:1 chat directly in the installed WhatsApp / WhatsApp Business app using the
 * native `whatsapp://` scheme — completely bypassing any Chrome / browser `wa.me` redirect hop.
 */
object WhatsAppLauncher {
    private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    fun openChat(context: Context, rawPhone: String, message: String? = null): Boolean {
        val nativeUriStr = WhatsAppRuleLogic.buildNativeWhatsAppUriString(rawPhone, message)
        if (nativeUriStr == null) {
            Toast.makeText(context, "Phone number unavailable for WhatsApp", Toast.LENGTH_SHORT).show()
            return false
        }
        val nativeUri = Uri.parse(nativeUriStr)
        val pm = context.packageManager

        // Prefer installed official WhatsApp or WhatsApp Business directly by package
        for (pkg in WHATSAPP_PACKAGES) {
            val intent = Intent(Intent.ACTION_VIEW, nativeUri)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = runCatching { pm.resolveActivity(intent, 0) }.getOrNull()
            if (resolved != null || runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                if (resolved != null) {
                    val launched = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                    if (launched) return true
                } else {
                    return true
                }
            }
        }

        // Unscoped native `whatsapp://` intent (never matches browsers)
        val genericNative = Intent(Intent.ACTION_VIEW, nativeUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(genericNative); true }.getOrDefault(false)) {
            return true
        }

        // Final fallback only if WhatsApp is not installed at all
        val phone = WhatsAppRuleLogic.normalizeWhatsAppPhoneDigits(rawPhone)
        val cleanMsg = message?.trim().orEmpty()
        val encoded = if (cleanMsg.isNotEmpty()) {
            runCatching { URLEncoder.encode(cleanMsg, "UTF-8") }.getOrDefault(cleanMsg)
        } else ""
        val fallbackUrl = buildString {
            append("https://wa.me/")
            if (phone.isNotEmpty()) append(phone)
            if (encoded.isNotEmpty()) append("?text=$encoded")
        }
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
