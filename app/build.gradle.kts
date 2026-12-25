import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// ---------------------------------------------------------------------------
// sherpa-onnx (offline speech recognition). The official prebuilt AAR from
// https://github.com/k2-fsa/sherpa-onnx/releases is 58 MB, too big for
// GitHub's web uploader, so the build downloads it once and checks its hash.
// ---------------------------------------------------------------------------
val sherpaVersion = "2.0.4"
val sherpaSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val sherpaAar = file("libs/sherpa-onnx-$sherpaVersion.aar")

fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}

if (!sherpaAar.isFile || sha256(sherpaAar) != sherpaSha256) {
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
    logger.lifecycle("Downloading $url")
    sherpaAar.parentFile.mkdirs()
    val part = File(sherpaAar.path + ".part")
    URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
    val actual = sha256(part)
    if (actual != sherpaSha256) {
        part.delete()
        throw GradleException("sherpa-onnx AAR checksum mismatch: expected $sherpaSha256, got $actual")
    }
    sherpaAar.delete()
    part.renameTo(sherpaAar)
}

android {
    namespace = "com.example.convoscribe"
    compileSdk = 36

    defaultConfig {
        // The ID Google Play knows the app by. It can never change after the
        // first upload to Play.
        applicationId = "net.rka.android"   // must match the app in Play Console
        minSdk = 26
        targetSdk = 36
        // Play needs a higher versionCode on every upload: CI uses the run number.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0) + 1
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"

        // Modern phones are all 64-bit ARM; shipping only this keeps the APK
        // around 40 MB instead of ~150 MB. Build with -Pemulator to add x86_64 for
        // testing on a PC emulator (the speech engine crashes under ARM translation).
        ndk {
            abiFilters += listOf("arm64-v8a")
            if (project.hasProperty("emulator")) abiFilters += listOf("x86_64")
        }
    }

    // Upload key for Google Play, supplied through environment variables (in CI:
    // GitHub secrets). Without them, the release bundle is built unsigned.
    val keystorePath = System.getenv("CONVOSCRIBE_KEYSTORE")
    signingConfigs {
        if (keystorePath != null && file(keystorePath).isFile) {
            create("upload") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("CONVOSCRIBE_STORE_PASSWORD")
                keyAlias = System.getenv("CONVOSCRIBE_KEY_ALIAS") ?: "upload"
                keyPassword = System.getenv("CONVOSCRIBE_KEY_PASSWORD")
                    ?: System.getenv("CONVOSCRIBE_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Shrinking stays off: sherpa-onnx's native code looks up its Kotlin
            // config classes by name, and R8 would rename them.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(files(sherpaAar))

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.room:room-runtime:2.8.2")
    implementation("androidx.room:room-ktx:2.8.2")
    ksp("androidx.room:room-compiler:2.8.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
