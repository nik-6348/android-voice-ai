package com.nik.voiceassistant.telecom

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.ui.screens.ShivDialerExperience
import com.nik.voiceassistant.ui.theme.NikVoiceTheme

/**
 * Dedicated standalone "Phone" app entrypoint (`icon=@mipmap/ic_dialer_launcher`,
 * `label="Phone"`, `taskAffinity="com.nik.voiceassistant.dialer"`).
 * Feels like Google Phone / iPhone Phone while powered by Shiv AI calling, Call History, and WhatsApp.
 */
class ShivDialerActivity : FragmentActivity() {

    private var initialDial by mutableStateOf<String?>(null)
    private var forceKeypad by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CallHandoffController.init(this)
        readDialIntent(intent)
        setContent {
            NikVoiceTheme {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(Modifier.fillMaxSize().systemBarsPadding()) {
                        ShivDialerExperience(
                            standaloneMode = true,
                            incomingDialNumber = initialDial,
                            openKeypadOnStart = forceKeypad,
                            onConsumedIncomingDial = { initialDial = null; forceKeypad = false }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readDialIntent(intent)
    }

    private fun readDialIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_DIAL || action == Intent.ACTION_VIEW) {
            val num = if (intent.data?.scheme == "tel") intent.data?.schemeSpecificPart.orEmpty() else ""
            initialDial = num
            forceKeypad = true
        }
    }
}
