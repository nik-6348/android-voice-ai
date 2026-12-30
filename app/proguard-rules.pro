# Proguard / R8 rules for Shiv (release builds)
# Keep line numbers for symbolicated crash reports via archived mapping.txt while hiding source paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep only Gson-serialized data models, AIDL interfaces, and Shizuku's reflective UserService entrypoint.
# Security, network, audio, and tool-execution internals are obfuscated and shrunk by R8.
-keep class com.nik.voiceassistant.TranscriptItem { *; }
-keep class com.nik.voiceassistant.VoiceOption { *; }
-keep class com.nik.voiceassistant.Choices { *; }
-keep class com.nik.voiceassistant.data.call.** { *; }
-keep class com.nik.voiceassistant.data.whatsapp.** { *; }
-keep class com.nik.voiceassistant.data.knowledge.** { *; }
-keep class com.nik.voiceassistant.data.dialer.** { *; }
-keep class com.nik.voiceassistant.data.history.** { *; }
-keep class com.nik.voiceassistant.data.macro.** { *; }
-keep class com.nik.voiceassistant.tools.ToolCallResponse { *; }
-keep class com.nik.voiceassistant.tools.VerifyResult { *; }
-keep class com.nik.voiceassistant.updater.OtaReleaseInfo { *; }
-keep class com.nik.voiceassistant.watchdog.CrashReport { *; }

# Shizuku spawns CallAudioInjectionService by class name inside com.android.shell (UID 2000)
-keep class com.nik.voiceassistant.ICallAudioInjectionService** { *; }
-keep class com.nik.voiceassistant.shizuku.CallAudioInjectionService {
    public <init>();
    public <init>(android.content.Context);
    *;
}
-keep class rikka.shizuku.** { *; }

# Gson
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses
# R8 full mode drops generic signatures that Gson reads (List<TranscriptItem> fields, TypeTokens)
-keep class com.google.gson.reflect.TypeToken { *; }
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Vosk (wake word) calls its native library through JNA, by class and method name
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

# Release builds drop routine logs (they can include what the user said or what was on screen);
# warnings and errors stay
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Tink (EncryptedSharedPreferences) references compile-time-only annotations
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
