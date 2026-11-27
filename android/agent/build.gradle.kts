import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The real app (plan v3 Parts 1-2): power + watchdog guard, autostart, HOME, HTTP API.
// Same APK on every projector, no master.
android {
    namespace = "io.github.bogdanr.polyorama.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.bogdanr.polyorama.agent"
        minSdk = 30
        ndk { abiFilters += "armeabi-v7a" }
        targetSdk = 30 // the projector runs Android 11: target exactly its runtime behaviour
        versionCode = (rootProject.extra["gitVersionCode"] as Int?) ?: 1
        versionName = (rootProject.extra["gitDescribe"] as String?) ?: "0.1-agent"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // gplayapi 4 (app sync AS3) is built with Kotlin 2.3; our 1.9 compiler reads its API this way.
        freeCompilerArgs += "-Xskip-metadata-version-check"
    }

    lint { targetSdk = 30; abortOnError = false }

    // The HY450's built-in camera over V4L2 (camera keystone + autofocus, `src/main/cpp/pcam.c`).
    ndkVersion = "26.3.11579264"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
            // Native staging off the source tree, like :kinect (AGENTS.md: build outputs on DATA).
            (rootProject.extra["hy300BuildDir"] as String?)?.let { buildStagingDirectory = file("$it/agent-cxx") }
        }
    }

    // The launcher picks its language itself (Settings, /api/launcher?lang=), not from the
    // system locale: a Play Store bundle must keep every language in the install.
    bundle { language { enableSplit = false } }
}

dependencies {
    implementation(project(":core"))
    // The scene drawers, shared with the phone (plan phone-ui v5 round 2).
    implementation(project(":scenes"))
    // Kinect v1 native library, loaded only in the ":kinect" process (KinectService).
    implementation(project(":kinect"))
    // aubio onsets for the Kinect mics (plan kinect-sound D1), also in the ":kinect" process.
    implementation(project(":audiofeatures"))
    // projectM music visuals (plan kinect-instruments-v5 M1.1), main process (MusicActivity).
    implementation(project(":musicviz"))
    // AMY synth: Pong's hit / miss / end-of-game sounds (plan kinect-pong-game-v4 Phase 8).
    implementation(project(":synth"))
    // Google Play, account-free (app sync plan v1, AS3). GPL-3.0-or-later, like us.
    implementation("com.auroraoss:gplayapi:4.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0") // its calls are suspend functions
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:1.9.24")
}

/**
 * Web UI assets (plan web-ui W4, W2.2), generated next to the hand-written `assets/web/`:
 *  - `i18n.json`: the launcher's strings.xml (EN default + every values-xx), so the web UI
 *    uses the same terms as the wall without a second copy;
 *  - `webgz/<file>`: a gzip copy of every web file (plus i18n.json, stored only there); the agent
 *    serves these with `Content-Encoding: gzip`. Not `web/<file>.gz`: AGP's asset merger takes
 *    `x.gz` for asset `x` and rejects the pair as duplicates.
 *  - in that copy of `index.html`, a `modulepreload` for every module of the web UI and a preload of
 *    i18n.json: the browser asks for them all at once instead of finding them one import at a time
 *    (owner: 'more than 10 s to show me Clips in this room'; over p1's 2.4 GHz link each round of
 *    imports cost a round trip, 13 s cold).
 */
abstract class WebAssets : DefaultTask() {
    @get:InputDirectory abstract val web: DirectoryProperty
    @get:InputDirectory abstract val res: DirectoryProperty
    @get:InputFile abstract val lightScript: RegularFileProperty
    @get:InputDirectory abstract val instrumentRes: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        outputDir.get().asFile.deleteRecursively()
        val out = outputDir.get().asFile.resolve("webgz")
        out.mkdirs()

        fun quote(s: String) = buildString {
            append('"')
            for (ch in s) when (ch) {
                '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n")
                else -> if (ch < ' ') append(String.format("\\u%04x", ch.code)) else append(ch)
            }
            append('"')
        }
        val langs = res.get().asFile.listFiles().orEmpty()
            .filter { it.name == "values" || Regex("values-[a-z]{2}").matches(it.name) }
            .filter { it.resolve("strings.xml").exists() }
            .sortedBy { it.name }
        val json = langs.joinToString(",\n", "{\n", "\n}\n") { dir ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(dir.resolve("strings.xml"))
            val instrumentDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(instrumentRes.get().asFile.resolve("${dir.name}/strings.xml").takeIf { it.exists() } ?: instrumentRes.get().asFile.resolve("values/strings.xml"))
            val instrumentNodes=instrumentDoc.getElementsByTagName("string")
            val ownNames=(0 until doc.getElementsByTagName("string").length).map { (doc.getElementsByTagName("string").item(it) as org.w3c.dom.Element).getAttribute("name") }.toSet()
            for(i in 0 until instrumentNodes.length) { val item=instrumentNodes.item(i) as org.w3c.dom.Element; if(item.getAttribute("name").startsWith("instrument_") && item.getAttribute("name") !in ownNames)doc.documentElement.appendChild(doc.importNode(item,true)) }
            val nodes = doc.getElementsByTagName("string")
            val entries = (0 until nodes.length).map { i ->
                val e = nodes.item(i) as org.w3c.dom.Element
                // Android escapes: \' \" \n \uXXXX; the rest is plain text.
                val v = e.textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
                    .replace(Regex("\\\\u([0-9a-fA-F]{4})")) { it.groupValues[1].toInt(16).toChar().toString() }
                "${quote(e.getAttribute("name"))}:${quote(v)}"
            }
            val lang = if (dir.name == "values") "en" else dir.name.removePrefix("values-")
            "${quote(lang)}:{" + entries.joinToString(",") + "}"
        }
        val src = web.get().asFile
        val files = src.walkTopDown().filter { it.isFile && !it.name.endsWith(".gz") }.map { it.relativeTo(src).path to it.readBytes() } +
            sequenceOf("i18n.json" to json.toByteArray(),"instrument/flow.js" to lightScript.get().asFile.readBytes())
        val modules = (listOf("vendor/preact-htm.js", "icons.js", "app.js") +
            src.resolve("app").walkTopDown().filter { it.isFile && it.name.endsWith(".js") }.map { it.relativeTo(src).path.replace('\\', '/') }.sorted().toList())
            .filter { src.resolve(it).isFile }
        val preload = modules.joinToString("") { "<link rel=\"modulepreload\" href=\"$it\">\n" } +
            "<link rel=\"preload\" href=\"i18n.json\" as=\"fetch\" crossorigin>\n"
        for ((rel, raw) in files) {
            val bytes = if (rel != "index.html") raw else {
                val page = raw.toString(Charsets.UTF_8)
                check("<script type=\"module\" src=\"app.js\"></script>" in page) { "index.html: the app.js script tag moved; the module preloads go before it" }
                page.replace("<script type=\"module\" src=\"app.js\"></script>", preload + "<script type=\"module\" src=\"app.js\"></script>").toByteArray()
            }
            val gz = out.resolve(rel)
            gz.parentFile.mkdirs()
            // No timestamp in the header: same input, same bytes (reproducible APK, stable ETag).
            val bo = ByteArrayOutputStream()
            GZIPOutputStream(bo).use { it.write(bytes) }
            val b = bo.toByteArray()
            for (i in 4..7) b[i] = 0
            gz.writeBytes(b)
        }
    }
}

val webAssets = tasks.register<WebAssets>("webAssets") {
    dependsOn(":musicviz:signalAtlas")
    lightScript.set(project(":musicviz").layout.buildDirectory.file("generated/signal/assets/light/flow.js"))
    web.set(layout.projectDirectory.dir("src/main/assets/web"))
    res.set(layout.projectDirectory.dir("src/main/res"))
    instrumentRes.set(project(":remote").layout.projectDirectory.dir("src/main/res"))
}

/**
 * The boot splash (agent brand/BootAnim): `src/bootanim/` (desc.txt, part0/, part1/ PNG frames,
 * made by tools/brand/make_bootanim.py) packed as `assets/bootanimation.zip` (1920x1080), plus
 * `assets/bootanimation_720.zip`, the same frames scaled here to 1280x720 for the HY300 panel (the
 * boot animation draws a frame at its own size, centred, so a 1080p frame would be cropped there).
 * Built here, not committed: zips never go into git (pre-commit hook). Entries are STORED,
 * desc.txt first, as Android's boot animation reads them.
 */
abstract class BootAnimZip : DefaultTask() {
    @get:InputDirectory abstract val frames: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val root = frames.get().asFile
        val outDir = outputDir.get().asFile
        outDir.deleteRecursively(); outDir.mkdirs()
        val files = listOf(root.resolve("desc.txt")) +
            listOf("part0", "part1").flatMap { p -> root.resolve(p).listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name } }
        fun pack(name: String, bytes: (File) -> ByteArray) =
            ZipOutputStream(outDir.resolve(name).outputStream()).use { z ->
                for (f in files) {
                    val b = bytes(f)
                    val e = ZipEntry(f.relativeTo(root).invariantSeparatorsPath)
                    e.method = ZipEntry.STORED; e.size = b.size.toLong(); e.compressedSize = b.size.toLong()
                    e.crc = CRC32().apply { update(b) }.value
                    e.time = 0L // the same bytes every build
                    z.putNextEntry(e); z.write(b); z.closeEntry()
                }
            }
        pack("bootanimation.zip") { it.readBytes() }
        val desc = root.resolve("desc.txt").readText()
        if (!desc.startsWith("1920 1080 ")) throw GradleException("bootanim desc.txt is not 1920x1080: ${desc.lineSequence().first()}")
        pack("bootanimation_720.zip") { f ->
            if (f.name == "desc.txt") desc.replaceFirst("1920 1080 ", "1280 720 ").toByteArray()
            else {
                val src = ImageIO.read(f) ?: throw GradleException("cannot read $f")
                val dst = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB)
                val g = dst.createGraphics()
                g.drawImage(src.getScaledInstance(1280, 720, Image.SCALE_AREA_AVERAGING), 0, 0, null)
                g.dispose()
                ByteArrayOutputStream().also { ImageIO.write(dst, "png", it) }.toByteArray()
            }
        }
    }
}

val bootAnim = tasks.register<BootAnimZip>("bootAnim") {
    frames.set(layout.projectDirectory.dir("src/bootanim"))
}

/**
 * The debloat profiles (agent Hardening): the provisioner's profile files (`provisioner/profiles`, one JSON per family), the one list of what
 * each projector family runs without, copied into `assets/profiles/` so a rooted wall re-applies
 * it at every start (owner 2026-11-16: "make it automatic").
 */
abstract class ProfileAssets : DefaultTask() {
    @get:InputDirectory abstract val profiles: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile.resolve("profiles")
        out.deleteRecursively(); out.mkdirs()
        profiles.get().asFile.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".json") }
            .forEach { it.copyTo(out.resolve(it.name)) }
    }
}

val profileAssets = tasks.register<ProfileAssets>("profileAssets") {
    profiles.set(rootProject.layout.projectDirectory.dir("provisioner/profiles"))
}

androidComponents {
    onVariants { v ->
        v.sources.assets?.addGeneratedSourceDirectory(webAssets, WebAssets::outputDir)
        v.sources.assets?.addGeneratedSourceDirectory(bootAnim, BootAnimZip::outputDir)
        v.sources.assets?.addGeneratedSourceDirectory(profileAssets, ProfileAssets::outputDir)
    }
}
