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
    // Universal Brain EEG encoder (plan muse-lab-v1 UB3): for now only GET /api/dev/brain/bench.
    implementation(project(":brain"))
    // Google Play, account-free (app sync plan v1, AS3). GPL-3.0-or-later, like us.
    implementation("com.auroraoss:gplayapi:4.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0") // its calls are suspend functions
    // Ferestre / Windows (plan camera-windows v1): live cameras over RTSP (the NVR's go2rtc) and HLS (webcams).
    // The probe's Media3 line: 1.4.x is the last one that builds with compileSdk 34.
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.21")
}

/**
 * Web UI assets (plan web-ui W4, W2.2), generated next to the hand-written `assets/web/`:
 *  - `i18n.json`: the launcher's strings.xml (EN default + every values-xx), so the web UI
 *    uses the same terms as the wall without a second copy;
 *  - `webgz/<file>`: a gzip copy of every web file (plus i18n.json, stored only there); the agent
 *    serves these with `Content-Encoding: gzip`. Not `web/<file>.gz`: AGP's asset merger takes
 *    `x.gz` for asset `x` and rejects the pair as duplicates.
 *  - in that copy of `index.html`, the web UI's module graph (`window.POLY_DEPS`: module -> its static
 *    imports) and its routes, and a small script that preloads the shell's modules and the opened
 *    page's (with all their imports) plus i18n.json: the browser asks for them at once instead of
 *    finding them one import at a time (owner: 'more than 10 s to show me Clips in this room'; over
 *    p1's 2.4 GHz link each round of imports cost a round trip, 13 s cold). Every page's modules were
 *    preloaded until web load plan WL3 (58 files, ~350 KB for any page); app.js preloads a page's
 *    modules the same way when it is opened.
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
        val perLang = langs.map { dir ->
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
                e.getAttribute("name") to v
            }
            val lang = if (dir.name == "values") "en" else dir.name.removePrefix("values-")
            lang to entries
        }
        fun langJson(lang: String, entries: List<Pair<String, String>>) = "${quote(lang)}:{" + entries.joinToString(",") { (k, v) -> "${quote(k)}:${quote(v)}" } + "}"
        val json = perLang.joinToString(",\n", "{\n", "\n}\n") { (l, e) -> langJson(l, e) }
        // One language per file for the web UI (web load plan WL3: both together were 100 KB gzipped),
        // each whole: a word the language lacks is the English one.
        val en = perLang.first { it.first == "en" }.second
        val oneLang = perLang.map { (l, e) ->
            val have = e.map { it.first }.toSet()
            "i18n-$l.json" to ("{" + langJson(l, e + en.filter { it.first !in have }) + "}\n").toByteArray()
        }
        val src = web.get().asFile
        val files = src.walkTopDown().filter { it.isFile && !it.name.endsWith(".gz") }.map { it.relativeTo(src).path to it.readBytes() } +
            sequenceOf("i18n.json" to json.toByteArray(),"instrument/flow.js" to lightScript.get().asFile.readBytes()) + oneLang
        // The module graph: every static import (`import … from './x.js'`, `export … from`) of the
        // shell and its pages, followed through to vendor/ and the Planner.
        val importRe = Regex("""(?:^|\n)[ \t]*(?:import|export)\s[^'";]*?from\s*['"](\.[^'"]+)['"]|(?:^|\n)[ \t]*import\s*['"](\.[^'"]+)['"]""")
        val deps = sortedMapOf<String, List<String>>()
        val todo = ArrayDeque(listOf("app.js") + src.resolve("app").walkTopDown().filter { it.isFile && it.name.endsWith(".js") }
            .map { it.relativeTo(src).path.replace('\\', '/') }.sorted())
        while (todo.isNotEmpty()) {
            val f = todo.removeFirst()
            if (f in deps || !src.resolve(f).isFile) continue
            val dir = src.resolve(f).parentFile
            val list = importRe.findAll(src.resolve(f).readText()).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
                .map { dir.resolve(it).normalize().relativeTo(src).path.replace('\\', '/') }.distinct().toList()
            deps[f] = list
            todo.addAll(list)
        }
        // Routes from app/shell/routes.js: `{ id: 'section', … pages: [ ['page', 'ICON', 'label', 'file.js', …] …`.
        val routes = linkedMapOf<String, String>()
        var section = ""
        for (line in src.resolve("app/shell/routes.js").readLines()) {
            Regex("""\{\s*id:\s*'(\w+)'""").find(line)?.let { section = it.groupValues[1] }
            Regex("""^\s*\['(\w+)',\s*'\w+',\s*'\w+',\s*'([\w/]+\.js)'""").find(line)?.let { m ->
                routes.putIfAbsent(section, m.groupValues[2])
                routes["$section/${m.groupValues[1]}"] = m.groupValues[2]
            }
        }
        check(routes.size > 10 && "home" in routes) { "app/shell/routes.js: the route table moved; the page preload reads it" }
        routes[""] = routes.getValue("home")
        fun jsMap(m: Map<String, Any>) = m.entries.joinToString(",", "{", "}") { (k, v) ->
            quote(k) + ":" + if (v is List<*>) v.joinToString(",", "[", "]") { quote(it.toString()) } else quote(v.toString())
        }
        // The words in the language the page used last (app.js remembers it), else the browser's.
        val preload = "<script>(function(){var l;try{l=localStorage.getItem('polyorama.lang.seen')}catch(e){}" +
            "if(l!=='en'&&l!=='ro')l=(navigator.language||'en').toLowerCase().indexOf('ro')===0?'ro':'en';window.POLY_LANG=l;" +
            "var k=document.createElement('link');k.rel='preload';k.as='fetch';k.crossOrigin='anonymous';k.href='i18n-'+l+'.json';document.head.appendChild(k)})()</script>\n" +
            "<script>window.POLY_DEPS=" +
            jsMap(deps.filterValues { it.isNotEmpty() }) + ";(function(){var R=" + jsMap(routes) + ",D=window.POLY_DEPS," +
            "h=location.hash.replace(/^#\\/?/,'').split('?')[0],f=R[h]||R[h.split('/')[0]],w=['app.js'],s={};" +
            "if(f)w.push('app/'+f);while(w.length){var m=w.pop();if(s[m])continue;s[m]=1;w.push.apply(w,D[m]||[]);" +
            "var l=document.createElement('link');l.rel='modulepreload';l.href=m;document.head.appendChild(l)}})()</script>\n"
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
