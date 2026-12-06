plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Every release must raise versionCode, otherwise the in-app updater ignores it.
// Test builds can override both: -PtrinityVersionName=0.1.1-rc1 -PtrinityVersionCode=2
val trinityVersionName = (findProperty("trinityVersionName") as String?) ?: "0.3.16"
val trinityVersionCode = (findProperty("trinityVersionCode") as String?)?.toInt() ?: 25

android {
    namespace = "dev.trinity"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.desquerteur.trinity"
        minSdk = 26
        targetSdk = 36
        versionCode = trinityVersionCode
        versionName = trinityVersionName
        ndk { abiFilters += ((findProperty("trinityAbis") as String?) ?: "arm64-v8a").split(",") } // -PtrinityAbis=arm64-v8a,x86_64 for emulator diagnostics
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing: keystore path and passwords come from environment variables so that
    // no secret is stored in the repository (see docs/BUILD.md).
    signingConfigs {
        create("release") {
            val ks = System.getenv("TRINITY_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("TRINITY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("TRINITY_KEY_ALIAS") ?: "trinity"
                keyPassword = System.getenv("TRINITY_KEY_PASSWORD") ?: System.getenv("TRINITY_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("TRINITY_KEYSTORE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    // The llama.cpp / whisper.cpp servers are shipped as lib*.so executables and must be
    // extracted to nativeLibraryDir to be executable (approach from DistAI).
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

base.archivesName.set("trinity-$trinityVersionName")

dependencies {
    implementation(project(":microfeatures"))
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    // Piper text frontend (espeak-ng based, GPL-3.0) used to phonemize text for Piper voices
    implementation("com.github.csukuangfj.piper-phonemize:piper-phonemize:v1.6.1")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-service:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2026.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.datastore:datastore-preferences:1.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")

    // microWakeWord inference (same runtime as Ava)
    implementation("com.google.ai.edge.litert:litert:1.4.1")

    // Cluster link and pairing endpoint
    implementation("io.ktor:ktor-server-cio:3.2.3")
    implementation("io.ktor:ktor-server-websockets:3.2.3")
    implementation("io.ktor:ktor-client-cio:3.2.3")
    implementation("io.ktor:ktor-client-websockets:3.2.3")

    // QR pairing
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    // Voice archive extraction (tar.bz2)
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
