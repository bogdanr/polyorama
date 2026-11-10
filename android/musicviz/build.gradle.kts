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
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") } // the walls are 32-bit; phones (remote) 64-bit
        // Static C++ runtime (phone-ui v5 round 2): the NDK's libc++_shared.so is 4 KB aligned, which
        // 16 KB page phones refuse to load; one self-contained libpolyviz.so suits the walls too.
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } }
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

// Offline standalone bundle of the same accepted vector scene; generated output stays on DATA.
val signalAssets=layout.buildDirectory.dir("generated/signal/assets")
val signalAtlas=tasks.register<Exec>("signalAtlas") {
    inputs.dir(layout.projectDirectory.dir("src/main/assets/light-study"))
    inputs.files(rootProject.file("tools/build_signal_atlas.py"),rootProject.file("web-preview/study_catalog.py"),rootProject.file("third_party/amy/src/patches.h"),rootProject.file("third_party/amy/src/pcm_tiny.h"),rootProject.file("third_party/amy/src/pcm_samples_tiny.h"))
    outputs.dir(signalAssets)
    commandLine("python3","-B",rootProject.file("tools/build_signal_atlas.py"),"--out",signalAssets.get().dir("light").asFile)
}
android.sourceSets["main"].assets.srcDir(signalAssets)
tasks.named("preBuild").configure { dependsOn(signalAtlas) }
