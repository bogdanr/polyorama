plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The phone remote (plan phone-remote v2, S3): a normal touch app that drives the walls.
// It is a separate app on purpose: the projector app is armeabi-v7a only, registers as HOME and
// owns the lamp/guard, so it must never run on a phone (Projector.isProjector refuses to).
// The portable instrument also runs AMY locally on 32-bit and 64-bit ARM phones.
android {
    testOptions.unitTests.all {
        it.systemProperty("instrument.webRoot",project(":agent").file("src/main/assets/web/instrument").absolutePath)
    }
    namespace = "io.github.bogdanr.polyorama.remote"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.bogdanr.polyorama.remote"
        minSdk = 29
        targetSdk = 34
        versionCode = (rootProject.extra["gitVersionCode"] as Int?) ?: 1
        versionName = (rootProject.extra["gitDescribe"] as String?) ?: "0.1-remote"
    }

    buildTypes {
        // Phone UI plan v4: the redesign adds no libraries, and R8 strips what :core and the
        // Kotlin stdlib bring that the phone never calls, so the release APK stays small. The app
        // uses no reflection (org.json is the platform's), so the stock rules are enough.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // CI's release key when set (root build.gradle.kts); otherwise the debug key, which on the dev host
            // is the release key's twin (same key pair), so it installs as-is.
            signingConfig = signingConfigs.findByName("polyoramaRelease") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint { abortOnError = false }
}

dependencies {
    // The phone allow-list (PhonePolicy) and the scene/mood ids come from the shared core.
    implementation(project(":core"))
    implementation(project(":synth"))
    // "Play on this phone" (phone-ui v5 round 2): the walls' own scene drawers and music visuals.
    implementation(project(":scenes"))
    implementation(project(":musicviz"))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.21")
    // The platform's org.json is only stubs on the host (RoomSwitchTest reads real answers).
    testImplementation("org.json:json:20231013")
}

// One handwritten instrument UI, bundled for offline use; no room downloads at runtime.
val instrumentAssets = layout.buildDirectory.dir("generated/instrumentAssets")
val bundleInstrument by tasks.registering {
    dependsOn(":musicviz:signalAtlas")
    inputs.dir(project(":agent").file("src/main/assets/web/instrument"))
    inputs.files(file("src/main/res/values/strings.xml"), file("src/main/res/values-ro/strings.xml"))
    inputs.file(project(":musicviz").layout.buildDirectory.file("generated/signal/assets/light/flow.js").get().asFile)
    outputs.dir(instrumentAssets)
    doLast {
        val out = instrumentAssets.get().asFile
        delete(out)
        for (dir in listOf("instrument","instrument-preview"))copy {
            from(project(":musicviz").layout.buildDirectory.file("generated/signal/assets/light/flow.js").get().asFile);into(out.resolve(dir))
        }
        copy { from(project(":agent").file("src/main/assets/web/instrument")); into(out.resolve("instrument")) }
        copy { from(project(":agent").file("src/main/assets/web/instrument")); into(out.resolve("instrument-preview")) }
        fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""
        val languages = listOf("en" to "values", "ro" to "values-ro").map { (lang, dir) ->
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file("src/main/res/$dir/strings.xml"))
            val strings = doc.getElementsByTagName("string")
            val entries = (0 until strings.length).map { strings.item(it) as org.w3c.dom.Element }.filter { it.getAttribute("name").startsWith("instrument_") }
            quote(lang) + ":{" + entries.joinToString(",") { quote(it.getAttribute("name")) + ":" + quote(it.textContent.replace("\\'", "'")) } + "}"
        }
        out.resolve("i18n.json").writeText("{" + languages.joinToString(",") + "}")
    }
}
android.sourceSets["main"].assets.srcDir(instrumentAssets)
tasks.named("preBuild").configure { dependsOn(bundleInstrument) }

// The scene drawers' assets (phone-ui v5 round 2): the same files the walls read, copied from the
// projector app at build time so a scene plays on the phone with no room in reach.
val sceneAssets = layout.buildDirectory.dir("generated/sceneAssets")
val bundleScenes by tasks.registering(Copy::class) {
    val agentAssets = project(":agent").file("src/main/assets")
    from(agentAssets) {
        include("sky/**", "cemetery/**", "flora/**", "varmints/**", "shapes/**", "web/engine/**", "web/fonts/**", "entity/**", "timemachine/**")
    }
    into(sceneAssets)
}
android.sourceSets["main"].assets.srcDir(sceneAssets)
tasks.named("preBuild").configure { dependsOn(bundleScenes) }
