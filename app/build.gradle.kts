plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.marin.talkingai"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.marin.talkingai"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"
        // Phones are ARM; leaving out x86 keeps the on-device voice detector small.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // A fixed signing key, so a newer APK installs over the old one
    // and Marin's memories and chat history are kept.
    signingConfigs {
        create("marin") {
            storeFile = file("marin.keystore")
            storePassword = "marin12345"
            keyAlias = "marin"
            keyPassword = "marin12345"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("marin")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("marin")
        }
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
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/versions/9/previous-compilation-data.bin",
            )
            pickFirsts += setOf("META-INF/*.version", "META-INF/io.netty.versions.properties")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // On-device voice activity detection (Silero VAD model, MIT) — tells your voice from background sound
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // Claude API (official Anthropic Java SDK)
    implementation("com.anthropic:anthropic-java:3.10.0")
}
