plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Audio features (plan 2026-10-15-polyorama-kinect-instruments-v4/-v5, :audiofeatures): aubio
// (GPL-3.0, vendored in android/third_party/aubio) onset, beat/tempo, pitch and note tracking on
// any mono stream: Kinect microphones (stomp timing), a room mic, a media player, the synth tap.
// Host test of the native part: src/test/native/run.sh.
android {
    namespace = "io.github.bogdanr.polyorama.audiofeatures"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    defaultConfig {
        minSdk = 30
        ndk { abiFilters += "armeabi-v7a" }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/audiofeatures-cxx") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}
