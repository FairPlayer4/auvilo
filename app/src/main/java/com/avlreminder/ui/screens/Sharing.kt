package com.avlreminder.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.avlreminder.cloud.Contact
import com.avlreminder.cloud.CloudIdentity
import com.avlreminder.cloud.CloudPhase
import com.avlreminder.cloud.CloudStatus
import com.avlreminder.protokoll.Fingerabdruck
import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.ui.AvlIcons
import com.avlreminder.ui.QrCodes
import com.avlreminder.ui.theme.Avl
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Einstellungen → Cloud → Teilen" (B3d-1, E-B3d-4): the own contact code as a QR code, scanning
 * the code of another person, and the contacts. Opening it brings the identity up to date
 * ([CloudActions.openSharing]). [pasteCode]: only in the debug build, a field for a code as text,
 * so that the test client can stand in for the other person.
 */
@Composable
fun SharingScreen(
    status: CloudStatus,
    contacts: List<Contact>,
    actions: CloudActions,
    pasteCode: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Avl.colors
    // The own code stays on screen while a step runs (the phase is Busy meanwhile).
    var lastReady by remember { mutableStateOf<CloudPhase.Ready?>(null) }
    LaunchedEffect(status.phase) { (status.phase as? CloudPhase.Ready)?.let { lastReady = it } }
    val ready = status.phase as? CloudPhase.Ready ?: lastReady
    var scanning by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf<String?>(null) }
    var pasted by rememberSaveable { mutableStateOf("") }
    var removing by remember { mutableStateOf<Contact?>(null) }
    LaunchedEffect(Unit) { actions.openSharing() }

    Column(modifier) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, Modifier.testTag("sharingBack")) { Icon(AvlIcons.Back, "Zurück", tint = c.text) }
            Text("Teilen", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Zum Teilen scannt ihr gegenseitig eure Codes, am besten nebeneinander. Der Server kennt nur die Konto-ID, " +
                    "nicht den Namen, den du hier vergibst.",
                color = c.muted, fontSize = 14.sp,
            )
            (status.phase as? CloudPhase.Busy)?.let { busy ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(busy.what, color = c.muted, fontSize = 14.sp)
                }
            }
            status.notes.forEach { Text(it, Modifier.testTag("sharingNote"), color = c.text, fontSize = 14.sp) }
            status.error?.let { SelectionContainer { Text(it, Modifier.testTag("sharingError"), color = c.strict, fontSize = 14.sp) } }

            Text("Mein Code", Modifier.padding(top = 8.dp), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            ready?.let { r ->
                val code = remember(r.account, r.fingerprint) { Kontaktcode(r.account, Fingerabdruck.ausText(r.fingerprint)).text }
                QrImage(code, Modifier.size(240.dp).testTag("sharingQr"))
                SelectionContainer {
                    Text(r.fingerprint, Modifier.testTag("sharingFingerprint"), color = c.text, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                }
                Text("Die andere Person sieht denselben Fingerabdruck, wenn sie deinen Code gescannt hat.", color = c.muted, fontSize = 13.sp)
            }

            Text("Kontakt hinzufügen", Modifier.padding(top = 8.dp), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (scanning) {
                ContactScanner(onCode = { scanning = false; naming = it })
                OutlinedButton(onClick = { scanning = false }, Modifier.testTag("sharingScanCancel")) { Text("Abbrechen") }
            } else {
                Button(onClick = { scanning = true }, Modifier.testTag("sharingScan")) { Text("Kontakt scannen") }
            }
            if (pasteCode) {
                OutlinedTextField(
                    value = pasted,
                    onValueChange = { pasted = it },
                    label = { Text("Code einfügen (Debug)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("sharingPaste"),
                )
                OutlinedButton(
                    onClick = { naming = pasted.trim(); pasted = "" },
                    enabled = pasted.isNotBlank(),
                    modifier = Modifier.testTag("sharingPasteTake"),
                ) { Text("Code übernehmen") }
            }

            Text("Kontakte", Modifier.padding(top = 8.dp), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (contacts.isEmpty()) Text("Noch keine Kontakte.", color = c.muted, fontSize = 14.sp)
            contacts.forEach { contact ->
                Row(Modifier.fillMaxWidth().testTag("contact"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(contact.name.ifBlank { "Ohne Namen" }, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(contact.fingerprint, color = c.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(
                            when (contact.xwing) {
                                true -> "Mit Post-Quanten-Schutz"
                                false -> "Klassisch: ein Gerät der Person ist älter als Android 17"
                                // KRITISCH: changed on this phone; never shared with until scanned again.
                                null -> "Schlüssel ungültig: bitte erneut scannen"
                            },
                            color = if (contact.xwing == null) c.strict else c.muted, fontSize = 13.sp,
                        )
                    }
                    TextButton(onClick = { removing = contact }, Modifier.testTag("contactRemove")) { Text("Entfernen", color = c.strict) }
                }
            }
        }
    }

    naming?.let { code ->
        NameDialog(
            onDone = { name ->
                naming = null
                actions.addContact(code, name)
            },
            onCancel = { naming = null },
        )
    }
    removing?.let { contact ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Kontakt entfernen?") },
            text = { Text("„${contact.name.ifBlank { "Ohne Namen" }}“ verschwindet von diesem Handy. Geteilte Reminder behaltet ihr beide, sie werden aber nicht mehr abgeglichen. Zum Teilen müsst ihr euch dann neu scannen.") },
            confirmButton = {
                TextButton(onClick = { removing = null; actions.deleteContact(contact.account) }, Modifier.testTag("contactRemoveConfirm")) {
                    Text("Entfernen", color = c.strict)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Abbrechen") } },
        )
    }
}

/** The name of a new contact; it stays on this phone (E-B3d-4). */
@Composable
private fun NameDialog(onDone: (String) -> Unit, onCancel: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Wie heißt die Person?") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(CloudIdentity.MAX_NAME) },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.testTag("contactName"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank(), modifier = Modifier.testTag("contactNameSave")) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Abbrechen") } },
    )
}

/** [text] as a QR code, black on white with a quiet zone of four modules, also in the dark theme. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QrCodes.matrix(text) }
    Canvas(modifier.background(Color.White)) {
        val cells = matrix.width + 2 * QUIET
        val cell = size.minDimension / cells
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset((x + QUIET) * cell, (y + QUIET) * cell), Size(cell, cell))
            }
        }
    }
}

private const val QUIET = 4

/**
 * The camera looking for a contact code (CameraX image analysis, ZXing). Other QR codes are passed
 * over; the first contact code goes to [onCode], once.
 */
@Composable
private fun ContactScanner(onCode: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    if (!allowed) {
        Button(onClick = { ask.launch(Manifest.permission.CAMERA) }, Modifier.testTag("sharingCameraAllow")) { Text("Kamera erlauben") }
        return
    }
    val current by rememberUpdatedState(onCode)
    val controller = remember { LifecycleCameraController(context).apply { setEnabledUseCases(CameraController.IMAGE_ANALYSIS) } }
    DisposableEffect(owner) {
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val found = AtomicBoolean(false)
        controller.setImageAnalysisAnalyzer(worker) { image ->
            image.use {
                if (found.get()) return@use
                val plane = it.planes[0]
                val buffer = plane.buffer.apply { rewind() }
                val data = ByteArray(plane.rowStride * it.height)
                buffer.get(data, 0, minOf(buffer.remaining(), data.size))
                val text = QrCodes.read(data, plane.rowStride, it.width, it.height)
                if (text != null && QrCodes.isContactCode(text) && found.compareAndSet(false, true)) main.execute { current(text.trim()) }
            }
        }
        controller.bindToLifecycle(owner)
        onDispose {
            controller.unbind()
            controller.clearImageAnalysisAnalyzer()
            worker.shutdown()
        }
    }
    AndroidView(
        factory = { PreviewView(it).apply { this.controller = controller } },
        modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(16.dp)),
    )
    Text("Den Code der anderen Person ins Bild halten.", color = Avl.colors.muted, fontSize = 13.sp)
}
