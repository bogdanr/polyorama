plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Kinect v1 (plan 2026-10-14-polyorama-kinect-interactive-v1, 2.1): libusb + libfreenect (vendored in
// android/third_party) and the native body pipeline (kbody.c), with a thin JNI class. Used by the
// agent's ":kinect" process. Host tests of the pipeline: src/test/native/run.sh.
android {
    namespace = "io.github.bogdanr.polyorama.kinect"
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
            // CMake's .cxx staging dir follows the build outputs off the source tree (AGENTS.md).
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/kinect-cxx") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}
