plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The phone remote (plan phone-remote v2, S3): a normal touch app that drives the walls.
// It is a separate app on purpose: the projector app is armeabi-v7a only, registers as HOME and
// owns the lamp/guard, so it must never run on a phone (Projector.isProjector refuses to).
// No native code here, so it installs on any arm64 phone.
android {
    namespace = "io.github.bogdanr.polyorama.remote"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.bogdanr.polyorama.remote"
        minSdk = 29
        targetSdk = 34
        versionCode = (rootProject.extra["gitCommitCount"] as Int?) ?: 1
        versionName = "0.1-remote" + ((rootProject.extra["gitDescribe"] as String?)?.let { "-$it" } ?: "")
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    // The phone allow-list (PhonePolicy) and the scene/mood ids come from the shared core.
    implementation(project(":core"))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:1.9.24")
}
