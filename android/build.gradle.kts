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

// Version stamped from git, so every installed APK says which commit it was built from:
// versionName = "<base>-<git describe --always --dirty>", versionCode = commit count.
// Outside a git checkout (e.g. a source tarball) both fall back to the module's defaults.
extra["gitDescribe"] = gitOut("describe", "--always", "--dirty", "--abbrev=8")
extra["gitCommitCount"] = gitOut("rev-list", "--count", "HEAD")?.toIntOrNull()
