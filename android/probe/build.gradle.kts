plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.bogdanr.polyorama.probe"
    compileSdk = 34
    // Kinect v1: libusb + libfreenect built from android/third_party (src/main/cpp).
    ndkVersion = "26.3.11579264"

    defaultConfig {
        applicationId = "io.github.bogdanr.polyorama.probe"
        minSdk = 30
        // The projector runs Android 11; target it so we see exactly its runtime behaviour.
        targetSdk = 30
        // Stamped from git in the root build.gradle.kts; the probe report shows both.
        versionCode = (rootProject.extra["gitCommitCount"] as Int?) ?: 1
        versionName = "0.1-probe" + ((rootProject.extra["gitDescribe"] as String?)?.let { "-$it" } ?: "")
        ndk { abiFilters += "armeabi-v7a" }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
            // CMake's .cxx staging dir follows the build outputs off the source tree (AGENTS.md).
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/probe-cxx") }
        }
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { targetSdk = 30; abortOnError = false }
}

// Only AndroidX dependency: Media3 for the plan 0.4 video spike (VideoActivity).
// 1.4.x is the last line that builds with compileSdk 34.
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.4.1")
}
