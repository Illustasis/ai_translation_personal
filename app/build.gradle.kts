plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val withWhisper = (project.findProperty("localWhisper") as String?)?.toBoolean() ?: false

// 固定签名：仓库里有 keystore/release.jks 就用它，这样每次出的 APK 签名一致，
// 可以直接覆盖安装，不用卸载丢配置。没有就退回 CI 的临时 debug 签名（每次都不一样）。
val stableKeyStore = rootProject.file("keystore/release.jks")
val hasStableKey = stableKeyStore.exists()

android {
    namespace = "io.github.jpzh"
    compileSdk = 34

    signingConfigs {
        if (hasStableKey) {
            create("stable") {
                storeFile = stableKeyStore
                storePassword = "jpzh2026"
                keyAlias = "jpzh"
                keyPassword = "jpzh2026"
            }
        }
    }

    defaultConfig {
        applicationId = "io.github.jpzh"
        minSdk = 29          // 内录音频采集(AudioPlaybackCapture)从 Android 10 开始
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0"
        if (withWhisper) {
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hasStableKey) signingConfig = signingConfigs.getByName("stable")
        }
        getByName("release") {
            isMinifyEnabled = false
            // 自用分发：直接用 debug 签名，装得上就行
            signingConfig = if (hasStableKey) {
                signingConfigs.getByName("stable")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    if (withWhisper) {
        ndkVersion = "26.1.10909125"
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.mlkit:translate:17.0.3")
}
