plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    packaging {
        // JavaMail ships these files in more than one jar.
        resources.excludes += setOf("META-INF/NOTICE.md", "META-INF/LICENSE.md", "META-INF/DEPENDENCIES")
    }
    namespace = "dev.expensetracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.expensetracker"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.0"
    }

    signingConfigs {
        // A fixed debug key checked into the repo, so every CI-built APK installs as an
        // update over the previous one (no uninstall, no data loss). Not for Play Store use.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Release (upload) key for Play Store builds. It is never committed: CI writes the
        // keystore from GitHub Secrets and passes these values as environment variables.
        // See "Release builds" in the README.
        val releaseStore = System.getenv("RELEASE_KEYSTORE_PATH")
        if (!releaseStore.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            // Without the release key (local builds, forks) fall back to the debug key so
            // `assembleRelease` still works. Such builds must not be uploaded to Play.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    // App lock: fingerprint, face or the phone's screen lock.
    implementation(libs.androidx.biometric)
    // On-device AI suggestions (Gemini Nano through Android AICore; nothing leaves the phone).
    implementation(libs.mlkit.genai.prompt)
    // Biometric brings an old Fragment; activity result APIs need 1.3+.
    implementation(libs.androidx.fragment.ktx)
    // IMAP client for reading Gmail with an app password.
    implementation(libs.android.mail)
    implementation(libs.android.activation)
    implementation(project(":parser"))
    // Watch app: sends it a read-only copy over the Wearable Data Layer (nearby watch only).
    implementation(project(":watchsync"))
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

// Robolectric normally downloads its Android runtime jar from Maven Central while the tests
// run, without retries, and a failed download fails the build. Resolve it through Gradle
// instead (cached between CI runs) and run Robolectric offline against that copy.
// Versions must match Robolectric 4.14.x (pre-instrumented v7). It loads SDK 34 for the
// tests (@Config) and also the compile SDK's (35) jar.
// One configuration per jar: in a single one Gradle would keep only the newest version.
val robolectricSdk34: Configuration by configurations.creating { isTransitive = false }
val robolectricSdk35: Configuration by configurations.creating { isTransitive = false }
dependencies {
    robolectricSdk34("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    robolectricSdk35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")
val copyRobolectricSdk by tasks.registering(Copy::class) {
    from(robolectricSdk34, robolectricSdk35)
    into(robolectricSdkDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricSdk)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.enabledSdks", "34,35")
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
    // Show test output and full stack traces in the CI log, which is all we can read from there.
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    doFirst {
        println("Robolectric jars: " + robolectricSdkDir.get().asFile.listFiles()?.joinToString { it.name })
    }
}
