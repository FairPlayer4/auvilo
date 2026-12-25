// Watch app for the session (V1.4a, design.md 17): remote and display only, the phone decides.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Upload-Schlüssel wie in app/build.gradle.kts (playstore.md B2): derselbe für Handy und Uhr.
val uploadStoreFile = providers.gradleProperty("avlUploadStoreFile").orNull.orEmpty().trim()
val uploadPassword = providers.gradleProperty("avlUploadPassword").orNull.orEmpty()
if (uploadStoreFile.isEmpty() != uploadPassword.isEmpty()) {
    throw GradleException("avlUploadStoreFile und avlUploadPassword nur zusammen setzen")
}

android {
    // Same applicationId and signing key as the phone app, or the Data Layer does not pair them.
    namespace = "com.avlreminder.wear"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.avlreminder"
        // As on the phone (anforderungen.md 8.1): costs nothing, test watches from Wear OS 5.
        minSdk = 34
        targetSdk = 36
        versionCode = 39
        versionName = "1.4a3"
    }

    signingConfigs {
        if (uploadStoreFile.isNotEmpty()) {
            create("upload") {
                storeFile = file(uploadStoreFile)
                storeType = "pkcs12"
                storePassword = uploadPassword
                keyAlias = "upload"
                keyPassword = uploadPassword
            }
        }
    }

    buildTypes {
        // Wie in app/build.gradle.kts: ohne R8 (playstore.md B1).
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload")
        }
        // Eigene Test-App "AuViLo Test" für Gerätetests durch Claude (docs/geraetetest.md F):
        // com.avlreminder.test mit eigenen Daten neben Kevins App. Nur mit tools/geraet.py benutzen.
        create("geraetetest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".test"
            matchingFallbacks += "debug"
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
        }
    }

    // As for :app, but without a baseline: the module starts without findings.
    lint {
        warningsAsErrors = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    implementation(project(":core"))
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    // The permission request (ActivityResult) needs a Fragment from 1.3; wear-ongoing brings 1.1 along.
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.wear.compose:compose-material3:1.7.2")
    implementation("androidx.wear.compose:compose-foundation:1.7.2")
    implementation("androidx.wear:wear-ongoing:1.1.0")
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.protolayout:protolayout-material3:1.4.2")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("androidx.wear.tiles:tiles-testing:1.6.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Robolectric lädt die Android-Jars sonst erst im Test selbst von Maven Central, ohne
// Wiederholung und ohne Gradle-Cache; in der CI scheiterte das am 2026-11-28 mit HTTP 429.
// Hier holt Gradle sie (mit Wiederholung, gradle.properties), Robolectric läuft offline.
// Die Versionen gehören zu Robolectric 4.17 und den SDKs der Tests (SDK 34 und 36); fehlt nach
// einem Update oder einem neuen SDK eines, scheitert der Test mit dem Namen des Jars.
// Eine Konfiguration je Jar: In einer gemeinsamen bliebe nur die höchste Version.
val robolectricSdk = listOf(
    "14-robolectric-10818077-i7",
    "16-robolectric-13921718-i7",
).map { version ->
    configurations.detachedConfiguration(
        dependencies.create("org.robolectric:android-all-instrumented:$version"),
    ).apply { isTransitive = false }
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")
val syncRobolectricSdk by tasks.registering(Sync::class) {
    robolectricSdk.forEach { from(it) }
    into(robolectricSdkDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricSdk)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
}
