plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val withWhisper = (project.findProperty("localWhisper") as String?)?.toBoolean() ?: false

android {
    namespace = "io.github.jpzh"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.jpzh"
        minSdk = 29          // 内录音频采集(AudioPlaybackCapture)从 Android 10 开始
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        if (withWhisper) {
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            // 自用分发：直接用 debug 签名，装得上就行
            signingConfig = signingConfigs.getByName("debug")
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
