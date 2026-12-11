plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Universal Brain encoder (plan 2026-12-11-polyorama-muse-lab-v1, UB3, :brain): Meta FAIR's Universal
// Brain Model, EEG encoder only, in plain C (src/main/cpp/ubm.c) behind a thin JNI. Weights are not in
// the APK: packs ubm-{tiny,small}-{f32,int8} on R2 (prefix brain/, CC BY-NC 4.0), made by
// android/tools/brain/convert.py. Host test against the PyTorch model: src/test/native/run.sh.
android {
    namespace = "io.github.bogdanr.polyorama.brain"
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
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/brain-cxx") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint { abortOnError = false }
}
