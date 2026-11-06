plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Third-party payload (Magisk, busybox) and our tiny C helpers are too large /
// not source for git. Everything is staged from the DATA toolchain at build time.
// Override with HY300_MAGISK_DIR / HY300_HELPER_DIR.
val magiskDir = System.getenv("HY300_MAGISK_DIR")
    ?: "/mnt/nvme0n1p6/hy300/toolchain/magisk/arm"
val helperDir = System.getenv("HY300_HELPER_DIR")
    ?: "/mnt/nvme0n1p6/hy300/toolchain/provisioner-helper"

val stagedAssets = layout.buildDirectory.dir("generated/provisionerAssets")
val stagedAgent = layout.buildDirectory.dir("generated/provisionerAgent")

// Polyorama itself rides along (owner, 2026-11-05): Prepare installs the agent from
// assets/polyorama/agent.apk before it roots, so one sideloaded APK sets up a unit. The probe
// is a dev tool and is not bundled; it goes on over adb once the unit is rooted.
val stageAgentApk by tasks.registering(Sync::class) {
    dependsOn(":agent:assembleDebug")
    from(project(":agent").layout.buildDirectory.dir("outputs/apk/debug")) {
        include("*.apk")
        rename { "agent.apk" }
    }
    into(stagedAgent.map { it.dir("polyorama") })
}

val stageProvisionerAssets by tasks.registering {
    // Without declared inputs Gradle keeps a stale staged dir when a profile or
    // a helper binary changes, and the APK silently ships the old ones.
    inputs.dir(helperDir).withPropertyName("helperDir")
    inputs.dir(magiskDir).withPropertyName("magiskDir")
    inputs.dir(rootProject.file("provisioner/profiles")).withPropertyName("profiles")
    outputs.dir(stagedAssets)
    doLast {
        val out = stagedAssets.get().asFile
        out.deleteRecursively()
        val bin = File(out, "bin").apply { mkdirs() }
        val magisk = File(out, "magisk").apply { mkdirs() }

        fun copyOrFail(src: File, dst: File) {
            if (!src.isFile) throw GradleException("missing build input: $src")
            src.copyTo(dst, overwrite = true)
        }

        // Device binaries, run as the app uid (no root needed to read/write the
        // raw eMMC on these firmwares: SELinux is permissive).
        for (n in listOf("magiskboot", "busybox", "magiskinit")) {
            copyOrFail(File(magiskDir, n), File(bin, n))
        }
        for (n in listOf("bcab", "crc32", "rawio")) {
            copyOrFail(File(helperDir, n), File(bin, n))
        }

        // Magisk payloads, pre-compressed on the host: the units have no `xz`
        // compressor (busybox xz is decompress-only). The names inside
        // overlay.d/sbin are the canonical Magisk ones (stub.xz, not stub.apk.xz).
        for ((n, outName) in listOf("magisk" to "magisk.xz", "stub.apk" to "stub.xz", "init-ld" to "init-ld.xz")) {
            val src = File(magiskDir, n)
            if (!src.isFile) throw GradleException("missing build input: $src")
            val xz = File(magisk, outName)
            val p = ProcessBuilder(
                "xz", "-9", "-C", "crc32", "--lzma2=dict=32KiB", "-c", src.absolutePath
            ).redirectOutput(xz).redirectErrorStream(false).start()
            val err = p.errorStream.readBytes().toString(Charsets.UTF_8)
            if (p.waitFor() != 0) throw GradleException("xz failed for $src: $err")
        }

        // Debloat profiles.
        val profiles = File(out, "profiles").apply { mkdirs() }
        rootProject.file("provisioner/profiles").listFiles()?.forEach {
            if (it.isFile && it.name.endsWith(".json")) it.copyTo(File(profiles, it.name), overwrite = true)
        }
    }
}

android {
    namespace = "io.github.bogdanr.polyorama.provisioner"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.bogdanr.polyorama.provisioner"
        minSdk = 30
        targetSdk = 30
        versionCode = 1
        versionName = "0.1"
    }

    sourceSets["main"].assets.srcDir(stagedAssets)
    sourceSets["main"].assets.srcDir(stagedAgent)
    // An APK is already a zip: store it as is, so it can be streamed straight into the installer.
    androidResources { noCompress += "apk" }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

tasks.named("preBuild") { dependsOn(stageProvisionerAssets, stageAgentApk) }
