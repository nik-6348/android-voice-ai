import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties
import java.util.TimeZone

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Release signing from keystore.properties (local, gitignored) OR CI environment variables
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

fun gitExec(vararg args: String): String? = runCatching {
    val proc = ProcessBuilder(listOf("git") + args.toList())
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val out = proc.inputStream.bufferedReader().readText().trim()
    if (proc.waitFor() == 0 && out.isNotBlank()) out else null
}.getOrNull()

val computedCommitCount: Int = (project.findProperty("versionCode")?.toString()?.toIntOrNull())
    ?: System.getenv("VERSION_CODE")?.toIntOrNull()
    ?: gitExec("rev-list", "--count", "HEAD")?.toIntOrNull()?.let { it + 40 }
    ?: 180

val exactGitTag: String? = gitExec("describe", "--tags", "--exact-match")
    ?.removePrefix("v")
    ?.takeIf { it.matches(Regex("""\d+\.\d+.*""")) }

val computedVersionName: String = (project.findProperty("versionName")?.toString()?.takeIf { it.isNotBlank() })
    ?: System.getenv("VERSION_NAME")?.removePrefix("v")?.takeIf { it.isNotBlank() }
    ?: exactGitTag
    ?: "1.0.$computedCommitCount"

val computedGitSha: String = System.getenv("GIT_SHA")?.take(8)?.takeIf { it.isNotBlank() }
    ?: gitExec("rev-parse", "--short=8", "HEAD")
    ?: "local"

val computedBuildTimeUtc: String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'").apply {
    timeZone = TimeZone.getTimeZone("UTC")
}.format(Date())

val resolvedStoreFile: String? = keystoreProps.getProperty("storeFile")
    ?: System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val resolvedStorePassword: String? = keystoreProps.getProperty("storePassword")
    ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val resolvedKeyAlias: String? = keystoreProps.getProperty("keyAlias")
    ?: System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val resolvedKeyPassword: String? = keystoreProps.getProperty("keyPassword")
    ?: System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.nik.voiceassistant"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nik.voiceassistant"
        minSdk = 26
        targetSdk = 34
        versionCode = maxOf(1, computedCommitCount)
        versionName = computedVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        // Vosk / JNA ship native libraries for every CPU; phones (and the arm emulator) only need 64-bit ARM
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        // Cloud Run (asia-south1): fast, WebSockets up to 60 min
        buildConfigField("String", "DEFAULT_WS_URL", "\"wss://nik-voice-536937000866.asia-south1.run.app/ws/live\"")
        buildConfigField("String", "GIT_SHA", "\"$computedGitSha\"")
        buildConfigField("String", "BUILD_TIME_UTC", "\"$computedBuildTimeUtc\"")
        buildConfigField("String", "GITHUB_REPO", "\"nik-6348/android-voice-ai\"")
        buildConfigField("String", "DEFAULT_OTA_URL", "\"https://api.github.com/repos/nik-6348/android-voice-ai/releases/latest\"")
        // No API key in the APK: it is entered in Settings on first launch and kept on the phone only
    }

    signingConfigs {
        if (!resolvedStoreFile.isNullOrBlank() &&
            !resolvedStorePassword.isNullOrBlank() &&
            !resolvedKeyAlias.isNullOrBlank() &&
            !resolvedKeyPassword.isNullOrBlank() &&
            file(resolvedStoreFile).exists()
        ) {
            create("release") {
                storeFile = file(resolvedStoreFile)
                storePassword = resolvedStorePassword
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // R8: smaller APK, obfuscated security internals, and routine logs stripped
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.11"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    // Networking & WebSocket
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    // Concurrency
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // JSON Parsing
    implementation(libs.gson)

    // Offline "Hi Nik" wake word (Vosk speech recognition; model in assets/model-en-in)
    implementation(libs.vosk.android)
    implementation(libs.jna) { artifact { type = "aar" } }

    // Encrypted storage for the device PIN (kept on the phone only)
    implementation(libs.androidx.security.crypto)
    // Hardware biometric / device credential gate for sensitive data & actions
    implementation(libs.androidx.biometric)
    // Background WorkManager sync (silent OTA checks, daily brief checks, retention pruning)
    implementation(libs.androidx.work.runtime.ktx)

    // Shizuku: non-root ADB shell (UID 2000) bridge for testing in-call audio injection/capture
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.junit)
}
