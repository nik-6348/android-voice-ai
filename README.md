# Shiv — 24/7 Autonomous Personal AI Phone Agent

**Shiv** is a personal-use, native Android autonomous AI agent built with **Kotlin**, **Jetpack Compose**, **Gemini Live WebSockets**, **Vosk offline wake-word**, **Android Accessibility & Telecom APIs**, and **Shizuku (UID 2000)**. Designed to run 24/7 on your own device without Play Store compromises, Shiv handles voice conversations, screen automation, live phone calls, WhatsApp replies, scheduled workflows, and local Tailscale/LAN webhooks.

---

## Core Capabilities

### 1. Always-On Voice & Fast-Path Execution
- **Offline Wake Word (`audio/WakeWordDetector.kt`)**: Continuous on-device Vosk (`assets/model-en-in`) detection for *"Hi Shiv"* / *"Hey Shiv"* with a 4-second audio preroll buffer and TLS pre-warming.
- **Full-Duplex Live Audio (`network/GeminiLiveClient.kt`, `network/LiveAudioWebSocketClient.kt`)**: 16 kHz PCM mic capture (`AudioRecordManager.kt`) and 24 kHz PCM playback (`AudioTrackManager.kt`) with instant barge-in flush and session resumption.
- **Zero-Latency Fast Path (`fastpath/LocalFastPathRouter.kt`)**: Deterministic `<1 ms` local execution for unambiguous toggles (flashlight, Wi-Fi, Bluetooth, DND, brightness, volume, media, navigation, time, app launch).

### 2. Screen Agent & Two-Tier Verification
- **Accessibility Control (`service/PhoneAgentService.kt`)**: Reads visible UI trees, captures window screenshots (API 30+/34+), performs taps/swipes/text entry, and supports PIN/password/pattern auto-unlock.
- **Stateful Planning (`tools/PlanEngine.kt`)**: Tracks multi-step tasks (`PENDING → RUNNING → VERIFYING → DONE/FAILED`) with live UI cards (`PlanCard`, `ResearchCard`, `TaskCompletionCard`).
- **Two-Tier Screen Verify (`tools/ElementVerifier.kt`, `tools/ScreenVerifier.kt`)**: Tier-1 local word-boundary element matching (`~0–5 ms`) with Tier-2 gateway vision fallback (`/v1/screen/verify`) when inconclusive.

### 3. Default Phone Dialer, Call Screening & AI Call Handoff
- **Standalone Dialer & In-Call UI (`telecom/ShivDialerActivity.kt`, `telecom/ShivInCallService.kt`, `telecom/ShivInCallActivity.kt`)**: Opt-in `ROLE_DIALER` replacement with T9 search, DTMF, Hold/Swap/Merge, proximity lock, and inline AI workspace.
- **Pre-Ring Call Screening (`telecom/ShivCallScreeningService.kt`)**: Opt-in `ROLE_CALL_SCREENING` for spam rejection, Away Mode silencing, and caller rules.
- **Live AI Call Handoff (`service/CallHandoffController.kt`)**: Hand live cellular or VoIP calls to Shiv (*Send to Shiv*), send mid-call whisper instructions, or *Take Over* anytime.
- **Shizuku Audio Injection (`shizuku/ShizukuCallBridge.kt`, `shizuku/CallAudioInjectionService.kt`)**: Non-root ADB shell (UID 2000) bridge for direct telephony uplink/downlink PCM routing, with speakerphone acoustic coupling fallback.
- **Call Recording & Summaries (`audio/CallRecorder.kt`, `data/call/CallSummaryGenerator.kt`, `ui/PostCallSummaryActivity.kt`)**: Encrypted call recordings, AI summaries, and extracted action items.

### 4. Headless Messaging, Catch-Up & Daily Brief
- **WhatsApp Auto-Reply (`service/MacroNotificationListener.kt`, `service/WhatsAppAutoReplyEngine.kt`, `service/DirectReplyManager.kt`)**: Headless `RemoteInput` replies (Auto-Send or Draft-First notifications) with burst circuit-breakers and per-contact/group rules.
- **Headless SMS (`service/DirectSmsManager.kt`)**: Direct SMS dispatch and inbox reading.
- **Catch-Up & Daily Brief (`service/CatchUpLogic.kt`, `service/DailyBriefManager.kt`)**: Person-wise WhatsApp thread digests, unreviewed call summaries, follow-up reminders, and morning/evening briefings.

### 5. 24/7 Automations & Tailscale Webhook Server
- **Macro Engine (`data/macro/MacroEngine.kt`, `data/macro/MacroDispatch.kt`)**: Triggers on voice phrases, schedules, notifications, incoming/missed calls, charger/Wi-Fi state, boot, broadcast events, polled conditions, and webhooks — with background goal queuing when the UI is closed.
- **Hardened Webhook Server (`service/WebhookServer.kt`)**: Local HTTP server on port `7474` accepting `POST /webhook/<path>` from loopback, RFC1918 LAN, or Tailscale (`100.64.0.0/10`) with HMAC-SHA256 (`X-Timestamp` + `X-Signature`) replay protection, `X-Webhook-Token` support, and per-IP brute-force lockout.

### 6. Encrypted Memory & Scoped Knowledge Base
- **Long-Term Memory (`data/memory/MemoryStore.kt`)**: Encrypted user facts and preferences (`remember_fact`, `recall_memory`, `forget_fact`).
- **Scoped Knowledge Base (`data/knowledge/KnowledgeBaseStore.kt`, `KnowledgeLogic.kt`)**: Keystore-encrypted personal RAG store with privacy tiers (`public_callers`, `contacts_only`, `clients_business`, `owner_only`) and full tool calling (`search_knowledge`, `list_knowledge`, `add_knowledge`, `update_knowledge`, `delete_knowledge`).

---

## Security, Privacy & Reliability

- **Action Guard (`security/ActionGuard.kt`)**: Risk-tiered confirmation gates (`Relaxed`, `Balanced`, `Strict`) for payments, wipes, dial codes, calls, sends, and deletes.
- **Taint-Mode Prompt Injection Firewall (`security/TaintTracker.kt`)**: Tracks untrusted screen, notification, and web observations and blocks unrequested privileged tools (SMS, calls, unlock, Knowledge Base edits, webhooks, sensitive intents) until confirmed.
- **Redaction & Encrypted Storage (`security/Redactor.kt`, `security/EncryptedFileVault.kt`, `SecurePrefs.kt`)**: Masks OTPs/PINs/card numbers before model/storage writes; stores keys, PINs, call recordings, and Knowledge Base entries with Android Keystore AES-256-GCM (`allowBackup=false`).
- **Biometric Gate (`security/BiometricGate.kt`)**: Hardware biometric / device credential lock for call recordings, API keys, and security settings.
- **Payment Guard (`service/PaymentGuard.kt`)**: Automatically pauses Accessibility during UPI/banking flows and restores it afterward.
- **Crash Watchdog & Self-OTA (`watchdog/CrashWatchdog.kt`, `updater/OtaUpdateManager.kt`)**: Emergency audio-mode recovery, Safe Mode after repeated crashes, and SHA-256 + signing-cert-pinned OTA updates (0-tap via Shizuku).

---

## Personal Build & Install Pipeline

This project is built for personal device installation (signed release APK via `keystore.properties`, gitignored):

```bash
# Run unit tests, build signed R8 release APK, verify cert, and install over ADB (preserves app data)
./scripts/ship.sh local

# Or run Gradle checks directly
./gradlew compileDebugKotlin testDebugUnitTest lintDebug --offline
```

### Recommended One-Time Device Setup (Personal Use)
1. Grant **Microphone**, **Phone/Contacts/SMS/Call Log**, **Notifications**, and **Battery Optimization Exemption** in Android Settings.
2. Enable **Accessibility Service** (*Shiv*) for screen control and **Notification Access** for WhatsApp/Catch-Up automation.
3. *(Optional)* Grant `WRITE_SECURE_SETTINGS` via ADB so `PaymentGuard` can auto-toggle Accessibility around UPI apps:
   ```bash
   adb shell pm grant com.nik.voiceassistant android.permission.WRITE_SECURE_SETTINGS
   ```
4. *(Optional)* Start **Shizuku** (Wireless Debugging) for direct telephony audio injection and 0-tap OTA installs.
5. *(Optional)* Set **Shiv** as Default Phone (`ROLE_DIALER`) and Call Screening (`ROLE_CALL_SCREENING`) app, and enable **Webhook Server (:7474)** over Tailscale for desktop/system automation.
