plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Synth engine (plan 2026-10-15-polyorama-kinect-instruments-v4/-v5, :synth): AMY (MIT, vendored in
// android/third_party/amy) rendered by our own AAudio stream, with a sample clock, scheduled
// events, MIDI in and an analysis tap. Reusable on its own: Kinect instruments, Synth Lab,
// ambient scenes, the music player. Host test of the native part: src/test/native/run.sh.
android {
    namespace = "io.github.bogdanr.polyorama.synth"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    defaultConfig {
        minSdk = 29
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/synth-cxx") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}
