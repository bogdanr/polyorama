import java.io.ByteArrayOutputStream
import java.awt.Image
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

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
// assets/polyorama/agent.apk before it roots, so one sideloaded APK sets up a unit.
val stageAgentApk by tasks.registering(Sync::class) {
    dependsOn(":agent:assembleDebug")
    from(project(":agent").layout.buildDirectory.dir("outputs/apk/debug")) {
        include("*.apk")
        rename { "agent.apk" }
    }
    into(stagedAgent.map { it.dir("polyorama") })
}

// The first-boot bundle (owner, 2026-11-12): the app copies assets/firstboot/ to its
// device-protected storage before the root restart, and the boot helper (root, post-fs-data)
// takes from there what an app uid could not do before the restart:
//   magiskbin/          Magisk's /data/adb/magisk set (the Magisk app normally installs it;
//                       without it magiskd loads no module: no splash, no low-latency audio)
//   bootanimation.zip   the agent's own splash, the same bytes (its BootAnim then finds it "active")
//   probe.apk           installed as root on the first boot (watchdog, run log), no extra tap
//   bootlogo*.bmp       the power-on logo u-boot shows before Android (HY450 family: /oem/bootlogo.bmp), 1080p + 720p,
//                       made here from the splash's first frame, so logo and animation are the same picture
val stagedFirstBoot = layout.buildDirectory.dir("generated/provisionerFirstBoot")
val stagedBootLogo = layout.buildDirectory.dir("generated/provisionerBootLogo")
val bootLogoFrame = rootProject.file("agent/src/bootanim/part0/0000.png")

// The power-on logo as the HY450's u-boot reads it: 24-bit BI_RGB BMP, BITMAPINFOHEADER, bottom-up,
// the same header as the vendor's own logos. Written by hand so no image library picks another
// header variant. Two sizes, because the vendor's logo comes in two (the boot helper only ever
// replaces a logo with the one of the very same format): 1920x1080 (HY350 Max p7, 2026-11-12) and
// 1280x720 (HY450 Max p3 after a reflash from the generic H726 image, whose u-boot is set up for
// 720p logos, 2026-11-13).
val makeBootLogo by tasks.registering {
    inputs.file(bootLogoFrame).withPropertyName("frame")
    outputs.dir(stagedBootLogo)
    doLast {
        val img = ImageIO.read(bootLogoFrame) ?: throw GradleException("cannot read $bootLogoFrame")
        if (img.width != 1920 || img.height != 1080) throw GradleException("boot logo frame is ${img.width}x${img.height}, want 1920x1080")
        fun bmp(src: BufferedImage): ByteArray {
            val w = src.width; val h = src.height
            val row = (w * 3 + 3) and 3.inv()  // 5760 and 3840: multiples of 4, no padding
            val data = row * h
            val out = ByteArrayOutputStream(54 + data)
            fun le(v: Int, n: Int) { for (i in 0 until n) out.write((v ushr (8 * i)) and 0xFF) }
            out.write('B'.code); out.write('M'.code); le(54 + data, 4); le(0, 4); le(54, 4)
            le(40, 4); le(w, 4); le(h, 4); le(1, 2); le(24, 2); le(0, 4); le(data, 4); le(3780, 4); le(3780, 4); le(0, 4); le(0, 4)
            for (y in h - 1 downTo 0) {
                for (x in 0 until w) {
                    val c = src.getRGB(x, y)
                    out.write(c and 0xFF); out.write((c shr 8) and 0xFF); out.write((c shr 16) and 0xFF)
                }
                repeat(row - w * 3) { out.write(0) }
            }
            return out.toByteArray()
        }
        fun scaled(w: Int, h: Int): BufferedImage {
            val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            val g = dst.createGraphics()
            g.drawImage(img.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING), 0, 0, null)
            g.dispose()
            return dst
        }
        val dir = File(stagedBootLogo.get().asFile, "firstboot").apply { deleteRecursively(); mkdirs() }
        File(dir, "bootlogo.bmp").writeBytes(bmp(img))
        File(dir, "bootlogo_1280x720.bmp").writeBytes(bmp(scaled(1280, 720)))
    }
}
val magiskBinFiles = listOf(
    "busybox", "init-ld", "magisk", "magiskboot", "magiskinit", "magiskpolicy",
    "stub.apk", "util_functions.sh", "boot_patch.sh", "addon.d.sh",
)
val stageFirstBoot by tasks.registering(Sync::class) {
    dependsOn(":agent:assembleDebug", ":probe:assembleDebug", makeBootLogo)
    doFirst {
        // Copied from the Magisk APK's lib/armeabi-v7a (lib<name>.so) and assets/; fail loudly.
        for (n in magiskBinFiles) if (!File(magiskDir, n).isFile) throw GradleException("missing build input: $magiskDir/$n")
    }
    from(magiskDir) {
        include(magiskBinFiles)
        into("firstboot/magiskbin")
    }
    from(project(":agent").layout.buildDirectory.dir("outputs/apk/debug").map { d ->
        d.asFileTree.matching { include("*.apk") }.files.map { zipTree(it) }
    }) {
        include("assets/bootanimation.zip")
        eachFile { path = "firstboot/bootanimation.zip" }
        includeEmptyDirs = false
    }
    from(project(":probe").layout.buildDirectory.dir("outputs/apk/debug")) {
        include("*.apk")
        rename { "probe.apk" }
        into("firstboot")
    }
    from(stagedBootLogo)
    into(stagedFirstBoot)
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
    sourceSets["main"].assets.srcDir(stagedFirstBoot)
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

tasks.named("preBuild") { dependsOn(stageProvisionerAssets, stageAgentApk, stageFirstBoot) }
