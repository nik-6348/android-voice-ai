package com.nik.voiceassistant;

import android.os.ParcelFileDescriptor;

/**
 * Runs inside Shizuku's UID 2000 (com.android.shell) process so audioserver grants
 * CALL_AUDIO_INTERCEPTION, MODIFY_AUDIO_ROUTING, CAPTURE_AUDIO_OUTPUT, and silent self-OTA without root.
 */
interface ICallAudioInjectionService {
    String getStatus();
    String probeCapabilities();
    String probeVoipAudioPolicy();
    String probePrivateMicIsolation();
    String playTestBeep(int freqHz, int durationMs, int strategy);
    boolean startUplink(int sampleRate, int strategy);
    int writeUplinkPcm(in byte[] data, int offset, int length);
    void stopUplink();
    boolean startDownlink(int sampleRate, int source);
    byte[] readDownlinkPcm(int maxBytes);
    void stopDownlink();
    boolean beginPrivateMicCapture(int sampleRate);
    boolean beginPrivateMicCaptureWithSource(int sampleRate, int audioSource);
    byte[] readPrivateMicPcm(int maxBytes);
    boolean endPrivateMicCapture(boolean restoreMuted);
    boolean startVoipUplink(int sampleRate);
    int writeVoipUplinkPcm(in byte[] data, int offset, int length);
    void stopVoipUplink();
    boolean startVoipDownlink(int sampleRate);
    byte[] readVoipDownlinkPcm(int maxBytes);
    void stopVoipDownlink();
    boolean acceptRingingCall();
    boolean endCall();
    int getCallState();
    String installPackageFromFd(in ParcelFileDescriptor apkFd, long apkSize);
    void registerClientDeathToken(IBinder token);
    void stopAllAudioAndReleaseMode();
    boolean setSystemSettingToggle(String feature, boolean enabled);
    boolean setScreenBrightness(int percent);
    boolean injectInput(String action, int x1, int y1, int x2, int y2, String text);
    boolean setMicMute(boolean muted);
    int getCallVolume();
    boolean setCallVolume(int index);
    boolean ensureSelfWriteSecureSettings();
    void destroy();
}
