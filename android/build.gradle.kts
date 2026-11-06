plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.24" apply false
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
// versionCode = commit count (only grows on main: the updater and Play compare on it).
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
extra["gitCommitCount"] = gitOut("rev-list", "--count", "HEAD")?.toIntOrNull()
