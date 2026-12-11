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
// Reusable media modules (plan 2026-10-15-polyorama-kinect-instruments-v5): each stands alone.
//   :synth          AMY synth engine + AAudio output (instruments, Synth Lab, ambient, player)
//   :musicviz       projectM visualizer on a GL surface (music player, instruments, parties)
//   :audiofeatures  aubio onset/tempo/pitch on any audio buffer (mics, taps, other apps)
//   :provisioner    one-tap root + debloat for Magcubic projectors (plan
//                   2026-10-20-magcubic-root-debloat-app-v1), separate product
listOf("core", "scenes", "kinect", "synth", "musicviz", "audiofeatures", "brain", "agent", "remote", "provisioner")
    .filter { file(it).isDirectory }.forEach { include(":$it") }
