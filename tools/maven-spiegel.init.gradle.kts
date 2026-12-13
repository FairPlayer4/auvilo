// Init-Skript nur für die CI (build.yml, release.yml): Gradle fragt zuerst Googles Spiegel von
// Maven Central, dann die Repositories aus den Settings wie sonst.
//
// Maven Central drosselt die geteilten GitHub-Runner (HTTP 429). Am 2026-12-13 lehnte es einen
// Runner ohne Gradle-Cache bei jeder Anfrage ab, auch für Kotlin-Plugin und BOMs, über die
// Wiederholung in gradle.properties hinaus. Der Spiegel liefert dieselben Dateien (geprüft an den
// SHA-1-Werten der Robolectric-Jars); die Prüfsummen des Backend-Clients
// (verification-metadata.xml) gelten unabhängig davon, woher eine Datei kommt.
//
// Ein Init-Skript gilt für alle Builds des Composite Builds, also auch für den Client aus dem
// Backend-Repo (settings.gradle.kts dort), ohne dessen Dateien zu ändern. Lokal wird es nicht
// benutzt.

val spiegel = "https://maven-central.storage-download.googleapis.com/maven2"

fun RepositoryHandler.spiegelZuerst() {
    // Ohne eigene Repositories nimmt Gradle seine Standards (z. B. das Plugin Portal); die
    // sollen nicht vom Spiegel verdrängt werden.
    if (isEmpty()) return
    val repo = maven {
        name = "MavenCentralSpiegel"
        url = uri(spiegel)
        // Diese Gruppen gibt es nur bei Google (google()); der Spiegel bräuchte für jede eine
        // vergebliche Anfrage.
        content {
            excludeGroupByRegex("androidx\\..*")
            excludeGroupByRegex("com\\.android\\..*")
        }
    }
    // maven {} hängt hinten an; nach vorn, damit Maven Central erst danach gefragt wird.
    remove(repo)
    addFirst(repo)
}

settingsEvaluated {
    pluginManagement.repositories.spiegelZuerst()
    dependencyResolutionManagement.repositories.spiegelZuerst()
}
