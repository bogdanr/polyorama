// Shared logic of the installation (plan v3 Part 4): SNTP + clock filter, timeline maths, the
// video sync controller and an N-projector simulator. Plain Kotlin/JVM, no Android classes, so
// it is unit-tested on the host (`hy300-build :core:test`) and used as-is by the agent APK.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.21")
}

tasks.test {
    useJUnit()
    // The suites run in several JVMs at once (2026-12-05: 1603 tests took 29 s in one, on every change to core).
    // Each test class still runs alone in its JVM, so tests share nothing more than before.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    // -Pquick: the inner loop's run, without the two suites that simulate whole nights and take most of the time
    // (AdultMuseTest 10-20 s, VarmintsMotionTest 2-6 s). The run before a merge is always the full one.
    if (project.hasProperty("quick")) filter { excludeTestsMatching("*AdultMuseTest"); excludeTestsMatching("*VarmintsMotionTest") }
    // The time machine's world dumps (plan time-machine v1): -Ptm.dump=<dir> [-Ptm.era= -Ptm.walls= -Ptm.h= -Ptm.seed=].
    systemProperty("java.awt.headless", "true")
    for (k in listOf("tm.dump", "tm.era", "tm.walls", "tm.h", "tm.seed", "tm.turn", "tm.lang", "tm.charge", "tm.wall", "tm.tag", "tm.voices", "tm.visit", "tm.prowl", "tm.heard", "tm.step", "tm.rows")) (project.findProperty(k) as String?)?.let { systemProperty(k, it) }
    testLogging {
        events("failed")
        showStandardStreams = true // the simulator test prints its summary
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// N-projector simulator on the host:
//   hy300-build :core:simulate -PsimArgs="--nodes 3 --minutes 20 --slow 0.1"
tasks.register<JavaExec>("simulate") {
    group = "verification"
    description = "Runs the N-node sync simulator (plan v3 4.1/4.3) and prints its summary."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.bogdanr.polyorama.core.sim.SimulatorKt")
    args = (project.findProperty("simArgs") as String?)?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
}
