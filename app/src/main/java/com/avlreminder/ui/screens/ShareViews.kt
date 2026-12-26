package com.avlreminder.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.cloud.Contact
import com.avlreminder.cloud.ShareInvitation
import com.avlreminder.cloud.ShareResult
import com.avlreminder.cloud.SharedWith
import com.avlreminder.core.rules.Shared
import com.avlreminder.data.ShareProblem
import com.avlreminder.ui.Format
import com.avlreminder.ui.rememberBusy
import com.avlreminder.ui.theme.Avl
import java.time.Instant
import java.time.ZoneId

/** "Teilen" in the form of an existing reminder (design.md 18). */
class ShareForm(
    val contacts: List<Contact>,
    /** With whom it is shared; null if it is not. */
    val shared: SharedWith?,
    /** Why it cannot be shared (`Shared.problem`); null if it can. */
    val problem: String?,
    /** Switched off or signed out: nothing is compared. */
    val paused: Boolean,
    /** What the person should know ([ShareTexts.warning]). */
    val warning: String?,
    /** [withoutXwing]: the person agreed to classic encryption, although the contact had X-Wing. */
    val onShare: (account: String, withoutXwing: Boolean, onResult: (ShareResult) -> Unit) -> Unit,
    /** Opens "Einstellungen → Cloud → Teilen". */
    val onContacts: () -> Unit,
)

/** The texts about a share, the same at the card and in the form. */
object ShareTexts {
    const val CLASSIC = "Ohne Post-Quanten-Schutz, weil ein Gerät älter als Android 17 ist."

    fun with(shared: SharedWith?): String? = shared?.takeIf { it.active && it.problem != ShareProblem.GONE }?.let { "geteilt mit ${it.name}" }

    /** What the person should know because something does not work; null if all is well. */
    fun warning(shared: SharedWith?, paused: Boolean, now: Instant, zone: ZoneId): String? = when {
        shared == null || !shared.active -> null
        shared.problem == ShareProblem.LOG -> "Abgleich angehalten: Die Daten vom Server passen nicht zusammen. Der Reminder läuft hier weiter."
        shared.problem == ShareProblem.GONE -> "Nicht mehr geteilt: Auf dem Server gibt es die Freigabe nicht mehr. Der Reminder läuft hier weiter."
        shared.problem == ShareProblem.XWING ->
            "Kein Abgleich mehr: Dieser Reminder ist mit Post-Quanten-Schutz geteilt, und den kann dieses Handy nicht. Er läuft hier weiter. Zum Abgleichen neu teilen."
        paused -> "Abgleich ruht, solange das Cloud-Backup aus oder abgemeldet ist."
        shared.partnerWithoutXwing ->
            "Das Handy von ${shared.name} kann diesen Reminder nicht mehr öffnen, weil ihm der Post-Quanten-Schutz fehlt. Zum Abgleichen neu teilen."
        else -> shared.syncedAt?.let { Shared.stalledSince(it, now, zone) }?.let {
            "Seit ${Format.since(it)} nicht abgeglichen" + (shared.reason?.let { reason -> ": $reason" } ?: ". Der Reminder läuft hier weiter.")
        }
    }

    /** Before sharing with a contact whose phone lost X-Wing (backend E-B3e-7). */
    fun withoutXwing(name: String): String =
        "Das Handy von $name kann den Schutz gegen künftige Quantencomputer nicht. Neu geteilte Reminder sind dann nur klassisch verschlüsselt. Trotzdem teilen?"

    const val RENEW = "Neu geteilt ersetzt die bisherige Freigabe. Die andere Person nimmt den Reminder noch einmal an und löscht dann den bisherigen."
}

@Composable
fun ShareSection(share: ShareForm, unsaved: Boolean, onContacts: () -> Unit = share.onContacts) {
    val c = Avl.colors
    val busy = rememberBusy()
    var asking by remember { mutableStateOf<Contact?>(null) }
    var askingWithoutXwing by remember { mutableStateOf<Contact?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val with = ShareTexts.with(share.shared)
    val renew = share.shared?.renewable == true
    fun start(contact: Contact, withoutXwing: Boolean) {
        error = null
        busy.run { done ->
            share.onShare(contact.account, withoutXwing) { result ->
                when (result) {
                    ShareResult.Shared -> Unit
                    is ShareResult.Failed -> error = result.reason
                    ShareResult.AskWithoutXwing -> askingWithoutXwing = contact
                }
                done()
            }
        }
    }
    Column(Modifier.testTag("share")) {
        share.warning?.let { Text(it, Modifier.testTag("shareWarning"), color = c.strict, fontSize = 14.sp) }
        if (with != null && !renew) {
            Text(
                "Dieser Reminder ist $with. Titel, Warum, Termine und Checkliste ändert ihr gemeinsam. Hat ihn eine Person erledigt, " +
                    "ist er für beide erledigt.",
                color = c.muted, fontSize = 13.sp,
            )
            if (share.shared?.classic == true) Text(ShareTexts.CLASSIC, Modifier.padding(top = 6.dp).testTag("shareClassic"), color = c.muted, fontSize = 13.sp)
            return@Column
        }
        when {
            share.problem != null -> Text(share.problem, Modifier.testTag("shareProblem"), color = c.muted, fontSize = 14.sp)
            share.paused -> Text("Teilen braucht das eingerichtete Cloud-Backup (Einstellungen → Cloud).", Modifier.testTag("shareProblem"), color = c.muted, fontSize = 14.sp)
            share.contacts.isEmpty() -> {
                Text("Zum Teilen scannt ihr zuerst gegenseitig eure Codes.", color = c.muted, fontSize = 14.sp)
                TextButton(onClick = onContacts, Modifier.testTag("shareContacts")) { Text("Kontakt hinzufügen ›", color = c.accent) }
            }
            else -> {
                if (renew) Text(ShareTexts.RENEW, Modifier.padding(vertical = 6.dp).testTag("shareRenew"), color = c.muted, fontSize = 14.sp)
                Text(
                    if (unsaved) "Erst die Änderungen speichern, dann teilen." else "Mit wem möchtest du diesen Reminder teilen?",
                    color = c.muted, fontSize = 14.sp,
                )
                share.contacts.forEach { contact ->
                    OutlinedButton(
                        onClick = { asking = contact },
                        // KRITISCH: a contact whose key no longer fits is not shared with until scanned again.
                        enabled = !busy.busy && !unsaved && contact.xwing != null,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("shareWith"),
                    ) {
                        Text(contact.name.ifBlank { "Ohne Namen" } + if (contact.xwing == null) " (bitte erneut scannen)" else "")
                    }
                }
                if (busy.busy) Text("Wird geteilt …", Modifier.padding(top = 6.dp), color = c.muted, fontSize = 14.sp)
            }
        }
        error?.let { Text(it, Modifier.padding(top = 6.dp).testTag("shareError"), color = c.strict, fontSize = 14.sp) }
    }
    asking?.let { contact ->
        val name = contact.name.ifBlank { "der Person" }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Mit $name teilen?") },
            text = {
                Text(
                    "Ihr seht und ändert dann beide Titel, Warum, Termine und Checkliste und seht, was wann erledigt ist. Nachweise, Notizen, " +
                        "Ziel und Strenge bleiben nur bei dir. Der Server kann nichts davon lesen." +
                        if (contact.xwing == false) "\n\n${ShareTexts.CLASSIC}" else "",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        start(contact, withoutXwing = false)
                    },
                    Modifier.testTag("shareConfirm"),
                ) { Text("Teilen") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Abbrechen") } },
        )
    }
    // KRITISCH: only this button agrees to classic encryption; dismissed, nothing is shared.
    askingWithoutXwing?.let { contact ->
        AlertDialog(
            onDismissRequest = { askingWithoutXwing = null },
            title = { Text("Ohne Post-Quanten-Schutz teilen?") },
            text = { Text(ShareTexts.withoutXwing(contact.name.ifBlank { "der Person" })) },
            confirmButton = {
                TextButton(onClick = { askingWithoutXwing = null; start(contact, withoutXwing = true) }, Modifier.testTag("shareWithoutXwing")) { Text("Trotzdem teilen") }
            },
            dismissButton = { TextButton(onClick = { askingWithoutXwing = null }) { Text("Abbrechen") } },
        )
    }
}

/** "Anna möchte ‚Bad putzen‘ mit dir teilen" (E-B3d-5). */
@Composable
fun InvitationCard(
    invitation: ShareInvitation,
    onAccept: (Long, (String?) -> Unit) -> Unit,
    onDecline: (Long, () -> Unit) -> Unit,
) {
    val c = Avl.colors
    // One for both buttons: accepted and declined at once must not happen.
    val busy = rememberBusy()
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.accentSoft)
            .padding(horizontal = 16.dp, vertical = 10.dp).testTag("invitation${invitation.id}"),
    ) {
        Text("${invitation.name} möchte „${invitation.title}“ mit dir teilen.", color = c.onAccentSoft, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Angenommen klingelt er auch hier, mit deinen eigenen Einstellungen.", color = c.onAccentSoft, fontSize = 13.sp)
        error?.let { Text(it, Modifier.testTag("invitationError"), color = c.strict, fontSize = 13.sp) }
        Row {
            TextButton(
                onClick = { busy.run { done -> onAccept(invitation.id) { error = it; done() } } },
                enabled = !busy.busy, modifier = Modifier.testTag("invitationAccept"),
            ) { Text("Annehmen") }
            TextButton(
                onClick = { busy.run { done -> onDecline(invitation.id, done) } },
                enabled = !busy.busy, modifier = Modifier.testTag("invitationDecline"),
            ) { Text("Ablehnen", color = c.muted) }
        }
    }
}
