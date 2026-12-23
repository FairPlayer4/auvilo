package com.avlreminder.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Whether the server and the other person may be believed is decided by the backend module
 * `protokoll` (`Freigaben.oeffnen`, `einladung`, `besteStufe`; backend E-B3e-6), so that the test
 * client checks the same. The app only says whom it expects. If this turns red: the rule belongs
 * there, with a test there.
 */
class TrustRuleTest {
    private val rules = mapOf(
        "members by the signed log" to Regex("""verwaltung\.(mitglieder|istMitglied|beitritt)"""),
        "who created the share" to Regex("""operationen\.first\(\)"""),
        "what both phones can" to Regex("""\w\.kannXwing\s*(&&|\|\|)|(&&|\|\|)\s*\w+\.kannXwing"""),
        "a log that got shorter" to Regex("""(letzteNummer|\blast|\.number)\s*[<>]"""),
    )

    private fun found(source: String) = rules.filterValues { it.containsMatchIn(source) }.keys.toList()

    @Test
    fun `die App prueft beim Teilen nicht selbst, was protokoll entscheidet`() {
        val file = File("src/main/java/com/avlreminder/cloud/CloudShares.kt")
        assertTrue("source not found from ${File(".").absolutePath}", file.isFile)
        assertEquals(emptyList<String>(), found(file.readText()))
    }

    @Test
    fun `der Test erkennt die Regeln, die frueher in der App standen`() {
        val before = """
            if (open.verwaltung.mitglieder.toSet() != setOf(sharing.account, partner)) return
            if (open.operationen.first().absender != partner) {
            val classic = !(shares.kannXwing && bundle.kannXwing)
            if (stand.letzteNummer < row.number) return problem(row, ShareProblem.LOG, null)
        """
        assertEquals(rules.keys.toList(), found(before))
    }
}
