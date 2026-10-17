plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Visualizer (plan 2026-10-15-polyorama-kinect-instruments-v4/-v5, :musicviz): projectM 4
// (LGPL-2.1, vendored in android/third_party/projectm) with its playlist library, on a
// GLSurfaceView. Audio-source agnostic (PcmSource / pushPcm): music player, synth, microphone.
// No presets in git; callers point it at a directory. Headless GPU bench: src/test/native/bench.sh.
android {
    namespace = "io.github.bogdanr.polyorama.musicviz"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    defaultConfig {
        minSdk = 30
        ndk { abiFilters += "armeabi-v7a" }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/musicviz-cxx") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    // ThermalPolicy / FramePacer (pure Kotlin): hy300-build :musicviz:testDebugUnitTest
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:1.9.24")
}
