import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Server des Cloud-Backups (Anf. 7.34 OV1): Adresse und Web-Client-ID stehen nicht im Repo,
// damit fremde Builds nicht Kevins Server treffen. Gelesen als Gradle-Property (-P, die
// gradle.properties in GRADLE_USER_HOME) oder aus local.properties. Ohne beide Werte blendet
// die App das Cloud-Backup aus; eine solche APK kommt nicht auf ein Handy mit Cloud-Backup.
val lokaleWerte = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText
    .map { text -> Properties().apply { load(text.reader()) } }
fun cloudWert(name: String): String =
    (providers.gradleProperty(name).orNull ?: lokaleWerte.orNull?.getProperty(name)).orEmpty().trim()
val cloudServerUrl = cloudWert("avlCloudServerUrl")
val cloudWebClientId = cloudWert("avlCloudWebClientId")
when {
    cloudServerUrl.isEmpty() && cloudWebClientId.isEmpty() ->
        // quiet statt warn: Der übliche Build läuft mit -q und zeigte eine Warnung nicht.
        logger.quiet("WARNUNG: avlCloudServerUrl und avlCloudWebClientId fehlen - Cloud-Backup ausgeblendet, " +
            "diese APK nicht auf ein Handy mit Cloud-Backup installieren.")
    cloudServerUrl.isEmpty() || cloudWebClientId.isEmpty() ->
        throw GradleException("avlCloudServerUrl und avlCloudWebClientId nur zusammen setzen")
    !cloudServerUrl.startsWith("https://") ->
        throw GradleException("avlCloudServerUrl muss mit https:// beginnen")
    !cloudWebClientId.endsWith(".apps.googleusercontent.com") ->
        throw GradleException("avlCloudWebClientId ist keine OAuth-Client-ID (*.apps.googleusercontent.com)")
}

// Upload-Schlüssel für den Play Store (playstore.md B2, Anf. 7.28 PS17): PKCS12 mit Alias
// "upload", nur über Gradle-Properties (in der CI aus den Secrets von release.yml), nie im Repo.
// Ohne beide Werte bleibt der Release-Build unsigniert; Debug ist davon nicht berührt.
// Gleicher Block in wear/build.gradle.kts: Handy und Uhr brauchen denselben Schlüssel.
val uploadStoreFile = providers.gradleProperty("avlUploadStoreFile").orNull.orEmpty().trim()
val uploadPassword = providers.gradleProperty("avlUploadPassword").orNull.orEmpty()
if (uploadStoreFile.isEmpty() != uploadPassword.isEmpty()) {
    throw GradleException("avlUploadStoreFile und avlUploadPassword nur zusammen setzen")
}

android {
    namespace = "com.avlreminder"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.avlreminder"
        minSdk = 34
        targetSdk = 37
        versionCode = 39
        versionName = "1.4a3"
        buildConfigField("String", "CLOUD_SERVER_URL", "\"$cloudServerUrl\"")
        buildConfigField("String", "CLOUD_WEB_CLIENT_ID", "\"$cloudWebClientId\"")
        // Instrumented tests only for what needs the real platform: X-Wing (TinkXwingGeraetTest),
        // on the emulator in the CI job "X-Wing" (build.yml).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
        // Release-Kandidat aus einem Tag (release.yml). Ohne R8, bis es eigene Regeln und einen
        // Gerätetest gibt (playstore.md B1); auf Kevins Handy kommt weiter Debug.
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
            // Ohne Cloud: Die Google-Anmeldung hängt am Paketnamen, und Testdaten gehören nicht dorthin.
            buildConfigField("String", "CLOUD_SERVER_URL", "\"\"")
            buildConfigField("String", "CLOUD_WEB_CLIENT_ID", "\"\"")
        }
    }

    // Die Schnittstelle für Claude gibt es auch in der Test-App.
    sourceSets.getByName("geraetetest") { kotlin.directories += "src/debug/java" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric reaches into JDK internals for SDK 37 (FileDescriptor in ApplicationSharedMemory).
            it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
        }
    }

    // Android Lint (Berechtigungen, API-Level, Compose, Manifest). Was beim Einführen schon da
    // war, steht in lint-baseline.xml; jeder neue Fund, auch eine Warnung, macht den Build rot.
    // Die Baseline schrumpft, wenn Funde behoben werden (lintDebug meldet dann "fixed").
    lint {
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        // Diese Funde entstehen ohne Codeänderung, sobald neue Versionen erscheinen; Updates
        // macht Kevin bewusst, sie sollen die CI nicht von allein rot machen.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))
    // Cloud-Backup: protokoll und verbindung aus ../avlreminder-backend/client
    // (Composite Build, settings.gradle.kts; docs/cloud-entscheidungen.md A-2).
    implementation("com.avlreminder.client:verbindung")
    // "Mit Google anmelden" for the cloud backup (A-4).
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    // Hourly cloud backup (cloud-entscheidungen.md A-9); Glance brings an older version along.
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    // Geofence and current position (V1.1b, tried in the spike)
    implementation("com.google.android.gms:play-services-location:21.4.0")
    // Watch app (V1.4a, design.md 17): messages to the watch nearby, no data items.
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")

    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.glance:glance-material3:1.2.0")

    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    // QR codes for contacts (B3d, E-B3d-4): open source, without network and Google services.
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    // The server of the shares in memory, held to the real one by a contract test (backend E-B3e-9).
    testImplementation(testFixtures("com.avlreminder.client:protokoll"))
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.test.ext:junit:1.3.0")
    // Compose tests drive Espresso; older versions call InputManager.getInstance(), which SDK 37 no longer has.
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("androidx.room:room-testing:2.8.5")
    testImplementation("androidx.work:work-testing:2.12.0")
    testImplementation(testFixtures(project(":core")))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

// Robolectric lädt die Android-Jars sonst erst im Test selbst von Maven Central, ohne
// Wiederholung und ohne Gradle-Cache; in der CI scheiterte das am 2026-11-28 mit HTTP 429.
// Hier holt Gradle sie (mit Wiederholung, gradle.properties), Robolectric läuft offline.
// Die Versionen gehören zu Robolectric 4.17 und den SDKs der Tests (SDK 34 und 37); fehlt nach
// einem Update oder einem neuen SDK eines, scheitert der Test mit dem Namen des Jars.
// Eine Konfiguration je Jar: In einer gemeinsamen bliebe nur die höchste Version.
val robolectricSdk = listOf(
    "14-robolectric-10818077-i7",
    "17-robolectric-15733970-i7",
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
    // Die Werte des Teilens (ShareVectorsTest, Backend E-B3e-9); als Eingabe, damit eine Änderung
    // nur dort den Test neu ausführt.
    val geteilteWerte = rootDir.resolve("../avlreminder-backend/proto/testvektoren/geteilte-werte.json")
    systemProperty("geteilte.werte", geteilteWerte.absolutePath)
    inputs.file(geteilteWerte).withPathSensitivity(PathSensitivity.NONE)
}
