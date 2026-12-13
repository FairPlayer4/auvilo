// Init-Skript nur für die CI (build.yml, release.yml): Gradle lädt alles, was sonst von Maven
// Central käme, von Googles Spiegel davon.
//
// Maven Central drosselt die geteilten GitHub-Runner (HTTP 429). Am 2026-12-13 lehnte es einen
// Runner ohne Gradle-Cache bei jeder Anfrage ab, auch für Kotlin-Plugin und BOMs, über die
// Wiederholung in gradle.properties hinaus. Ein 429 zählt für Gradle nicht als „nicht gefunden“:
// Es fragt dann auch die übrigen Repositories nicht mehr. Deshalb wird Maven Central nicht nur
// ergänzt, sondern ersetzt. Der Spiegel liefert dieselben Dateien (geprüft an den SHA-1-Werten
// der Robolectric-Jars); die Prüfsummen des Backend-Clients (verification-metadata.xml) gelten
// unabhängig davon, woher eine Datei kommt.
//
// Ein Init-Skript gilt für alle Builds des Composite Builds, also auch für den Client aus dem
// Backend-Repo (settings.gradle.kts dort), ohne dessen Dateien zu ändern. Lokal wird es nicht
// benutzt.

val central = "https://repo.maven.apache.org/maven2"
val spiegel = "https://maven-central.storage-download.googleapis.com/maven2"

// mavenCentral() zeigt danach auf den Spiegel; Name und Reihenfolge bleiben.
fun RepositoryHandler.centralUmleiten() {
    withType(MavenArtifactRepository::class.java).forEach { repo ->
        if (repo.url.toString().trimEnd('/') == central) repo.url = uri(spiegel)
    }
}

// Das Plugin Portal leitet Downloads auf Maven Central weiter. Steht es vor mavenCentral()
// (wie im Backend-Client), soll der Spiegel vorher gefragt werden.
fun RepositoryHandler.spiegelZuerst() {
    // Ohne eigene Repositories nimmt Gradle seine Standards (Plugin Portal); die bleiben.
    if (isEmpty()) return
    val repo = maven {
        name = "MavenCentralSpiegel"
        url = uri(spiegel)
        // Diese Gruppen gibt es nur bei Google; der Spiegel bräuchte für jede eine vergebliche Anfrage.
        content {
            excludeGroupByRegex("androidx\\..*")
            excludeGroupByRegex("com\\.android\\..*")
        }
    }
    // maven {} hängt hinten an; nach vorn.
    remove(repo)
    addFirst(repo)
}

settingsEvaluated {
    pluginManagement.repositories.centralUmleiten()
    pluginManagement.repositories.spiegelZuerst()
    dependencyResolutionManagement.repositories.centralUmleiten()
}
