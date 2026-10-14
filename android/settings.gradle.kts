pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "polyorama"

// Phase 0 probe: answers the v3 privilege-ladder questions (plan Part 1.2) on the real unit.
include(":probe")

// Lane modules (plans/2026-10-12-hy300-parallel-lanes-v2.md): included once their directory
// exists, so main and every lane worktree configure whatever they actually contain.
//   :core   shared pure-Kotlin logic (SNTP, timeline, sync), unit-tested on the host (lane H)
//   :agent  the real app, io.github.bogdanr.polyorama.agent (lane A)
//   :kinect native Kinect v1 library (libusb + libfreenect + body pipeline), used by :agent
listOf("core", "kinect", "agent").filter { file(it).isDirectory }.forEach { include(":$it") }
