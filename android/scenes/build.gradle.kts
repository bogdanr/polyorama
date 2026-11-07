plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The walls' scene renderer (plan phone-ui v5 round 2): the GLES 3.0 drawers of the built-in scenes
// and the mood packs, shared by the projector app (:agent) and the phone (:remote, "Play on this
// phone"). Everything a drawer needs from the wall (log, settings, Kinect bodies, packs) comes
// through SceneHost. Assets stay in :agent (src/main/assets); the phone copies the ones it needs.
android {
    namespace = "io.github.bogdanr.polyorama.scenes"
    compileSdk = 34

    defaultConfig { minSdk = 29 }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    api(project(":core"))
}
