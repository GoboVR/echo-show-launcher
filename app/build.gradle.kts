plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.echoshow"
    androidResources { noCompress += "onnx" }
    compileSdk = 35

    defaultConfig {
        applicationId = "app.echoshow"
        // The Echo Show 5 (2nd gen) runs LineageOS 18.1 = Android 11 (API 30), 32-bit ARM, ~1 GB RAM.
        minSdk = 30
        targetSdk = 30
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += setOf("armeabi-v7a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging {
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true; buildConfig = true }
}


dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Background video (hardware H.264 / HEVC decode on the MT8163).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    // Sendspin speaker: WebSocket server, JSON, and X25519 (Android has it built in only from 13).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-cio:2.3.12")
    implementation("io.ktor:ktor-server-websockets:2.3.12")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")

    // YouTube panel: local PipePipeExtractor + timeago-parser JARs, kept at the repository root
    implementation(files(rootProject.file("libs/extractor-v5.6.2.jar")))
    implementation(files(rootProject.file("libs/timeago-parser-v5.6.2.jar")))

    // Extras needed by PipePipeExtractor / SABR player
    implementation("com.google.protobuf:protobuf-java:4.35.1")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("org.nibor.autolink:autolink:0.12.0")
    implementation("org.apache.commons:commons-lang3:3.20.0")
    implementation("org.brotli:dec:0.1.2")
    implementation("org.java-websocket:Java-WebSocket:1.6.0")
    implementation("com.github.TeamNewPipe:nanojson:1d9e1aea9049fc9f85e68b43ba39fe7be1c1f751")
    // PipePipeExtractor's generated protobuf classes (SABR) run on Square Wire at runtime.
    implementation("com.squareup.wire:wire-runtime:6.4.1")
}
