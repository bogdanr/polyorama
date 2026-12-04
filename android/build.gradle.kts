plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.21" apply false
}

fun gitOut(vararg args: String): String? = try {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
} catch (e: Exception) {
    null
}

// On the dev host, build outputs go to the DATA partition (see AGENTS.md), not the source tree.
// Without HY300_BUILD_ROOT (e.g. other contributors) Gradle uses the default build/ dirs.
// Each working tree gets its own output dir, so parallel lane worktrees never overwrite each
// other's APKs: build/android-<tag>/<project>. The tag is HY300_BUILD_TAG, else derived from
// the branch (lane/a-agent -> a-agent; main -> none, i.e. build/android/).
val hy300BuildDir: String? = System.getenv("HY300_BUILD_ROOT")?.let { root ->
    val tag = System.getenv("HY300_BUILD_TAG")?.trim()
        ?: when (val br = gitOut("rev-parse", "--abbrev-ref", "HEAD")) {
            null, "main", "master", "HEAD" -> ""
            else -> br.removePrefix("lane/").replace('/', '-')
        }
    if (tag.isEmpty()) "$root/build/android" else "$root/build/android-$tag"
}
extra["hy300BuildDir"] = hy300BuildDir

hy300BuildDir?.let { dir ->
    allprojects {
        layout.buildDirectory.set(file("$dir/${project.name}"))
    }
}

// The `dev` build type (2026-12-04, owner: 'iterate quickly ... but also have the apps working well'): what the
// dev host puts on the walls. Built as fast as debug (no shrinking) but not debuggable, so ART compiles it and its
// libraries like a release: the debug build runs the boot classpath interpreted (p3, VMS-1 profiled: 38% of all CPU
// in core-oj.jar). Libraries fall back to their release variant (optimized native code: the synth). It says it is a
// dev build (the bool resource polyorama_dev_build, Sys.devBuild), so the updater still leaves it alone and the dev
// endpoints answer. `hy300-build :agent:assembleDev`.
subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            // (a build that isn't debuggable runs lint's "vital" checks first: a minute, and they never stop a build here)
            lint { checkReleaseBuilds = false }
            defaultConfig { resValue("bool", "polyorama_dev_build", "false") }
            buildTypes {
                getByName("debug") { resValue("bool", "polyorama_dev_build", "true") }
                create("dev") {
                    initWith(getByName("debug"))
                    isDebuggable = false
                    isJniDebuggable = false
                    isMinifyEnabled = false
                    matchingFallbacks += listOf("release")
                    resValue("bool", "polyorama_dev_build", "true")
                }
            }
        }
    }
}

// Kotlin 2 (2026-12-04): JVM 17 bytecode for every module (was each module's kotlinOptions).
subprojects {
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
}

// Release signing (CI, .github/workflows/release.yml): when POLYORAMA_KEYSTORE points at a
// keystore, every app's release build is signed with it. Without it release APKs stay unsigned,
// as before; debug builds are untouched.
System.getenv("POLYORAMA_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { keystore ->
    subprojects {
        plugins.withId("com.android.application") {
            extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
                val release = signingConfigs.create("polyoramaRelease") {
                    storeFile = file(keystore)
                    storePassword = System.getenv("POLYORAMA_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("POLYORAMA_KEY_ALIAS")
                    keyPassword = System.getenv("POLYORAMA_KEY_PASSWORD")
                        ?: System.getenv("POLYORAMA_KEYSTORE_PASSWORD")
                }
                buildTypes.matching { it.name == "release" }.configureEach { signingConfig = release }
            }
        }
    }
}

// The dev host signs every build, debug included, with the release key (plan updates-v1): walls run
// the published release-signed APKs, and Android only installs an update signed with the same key,
// so a dev build must carry it too. POLYORAMA_SIGNING names a properties file (storeFile,
// storePassword, keyAlias, keyPassword; on DATA, mode 600, never in git), set by env.sh when the
// file exists. Without it, debug builds keep the debug key.
System.getenv("POLYORAMA_SIGNING")?.takeIf { it.isNotBlank() && file(it).isFile }?.let { path ->
    val p = java.util.Properties().apply { file(path).inputStream().use { load(it) } }
    subprojects {
        plugins.withId("com.android.application") {
            extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
                val key = signingConfigs.create("polyoramaHost") {
                    storeFile = file(p.getProperty("storeFile"))
                    storePassword = p.getProperty("storePassword")
                    keyAlias = p.getProperty("keyAlias")
                    keyPassword = p.getProperty("keyPassword") ?: p.getProperty("storePassword")
                }
                buildTypes.configureEach { signingConfig = key }
            }
        }
    }
}

// Version stamped from git, so every installed APK says which commit it was built from (plan
// updates-v1): versionName = "<commit date yyyy.MM.dd, UTC>-g<sha8>[-dirty]" (2026.11.06-g69f521ff),
// versionCode = minutes from 2026-01-01 UTC to the newest commit time in HEAD's history (see gitVersionCode).
// Outside a git checkout (e.g. a source tarball) both fall back to the module's defaults.
fun gitVersionName(): String? {
    val sha = gitOut("rev-parse", "--short=8", "HEAD") ?: return null
    val date = try {
        providers.exec {
            commandLine("git", "log", "-1", "--format=%cd", "--date=format-local:%Y.%m.%d")
            environment("TZ", "UTC")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim()
    } catch (e: Exception) { "" }.ifEmpty { "0000.00.00" }
    val dirty = gitOut("describe", "--always", "--dirty")?.endsWith("-dirty") == true
    return "$date-g$sha" + if (dirty) "-dirty" else ""
}
extra["gitDescribe"] = gitVersionName()
// The updater, Android and Play refuse a lower versionCode, so it must only grow, whatever happens to
// the history. A commit count doesn't: squashing VMS-1's 35 lane commits into one took main from the
// lane build's 831 to 799 (2026-11-14), and every wall on 831 refused main. Commit times do: a squash,
// rebase or cherry-pick makes new commits with new times, and the newest time in the whole history
// (not only HEAD's) keeps a commit with an odd date from pulling it back. Minutes fit an Int (Play's
// limit 2,100,000,000) for thousands of years; 2026-11-14 is about 458,000.
fun gitVersionCode(): Int? {
    val newest = gitOut("log", "--format=%ct", "HEAD")?.lineSequence()?.mapNotNull { it.trim().toLongOrNull() }?.maxOrNull() ?: return null
    return ((newest - 1_767_225_600L) / 60).toInt().coerceAtLeast(1) // 1_767_225_600 = 2026-01-01T00:00:00Z
}
extra["gitVersionCode"] = gitVersionCode()
