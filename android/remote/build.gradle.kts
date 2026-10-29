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
        // Phone UI plan v4: the redesign adds no libraries, and R8 strips what :core and the
        // Kotlin stdlib bring that the phone never calls, so the release APK stays small. The app
        // uses no reflection (org.json is the platform's), so the stock rules are enough.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // No release keystore on the dev host: sign with the debug key so it installs as-is.
            signingConfig = signingConfigs.getByName("debug")
        }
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
