package com.avlreminder.alarm

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.avlreminder.system.Diag
import com.avlreminder.ui.theme.Avl
import java.io.File

/**
 * Camera preview and shutter; the photo goes to filesDir/proofs/, never to the gallery.
 * [keys]: the volume keys release the shutter while the preview is on screen, at least half of it;
 * scrolled away (photo and text), they change the volume as usual (N2a, Review 2026-11-18). While
 * the camera starts or is not available, the keys are taken without a photo.
 */
@Composable
fun ProofCamera(occurrenceId: Long, keys: ShutterKeys? = null, onPhoto: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    if (!allowed) {
        Button(onClick = { ask.launch(Manifest.permission.CAMERA) }, Modifier.fillMaxWidth()) { Text("Kamera erlauben") }
        return
    }

    val controller = remember { LifecycleCameraController(context).apply { setEnabledUseCases(CameraController.IMAGE_CAPTURE) } }
    DisposableEffect(owner) {
        controller.bindToLifecycle(owner)
        onDispose { controller.unbind() }
    }
    val shutter = remember { PhotoShutter() }
    LaunchedEffect(controller) {
        val started = controller.initializationFuture
        started.addListener(
            {
                val failure = runCatching { started.get() }.exceptionOrNull()
                shutter.camera = if (failure == null) CameraStart.READY else CameraStart.UNAVAILABLE
                if (failure != null) Diag.log("proof camera not available: $failure")
            },
            ContextCompat.getMainExecutor(context),
        )
    }
    fun failed(e: Exception) {
        shutter.failed()
        Toast.makeText(context, "Foto fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
    }
    fun take() = shutter.release(::failed) {
        val file = File(context.filesDir, "proofs/occ-$occurrenceId-${System.currentTimeMillis()}.jpg")
        file.parentFile?.mkdirs()
        controller.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = onPhoto(file.path)
                override fun onError(e: ImageCaptureException) = failed(e)
            },
        )
    }
    val currentTake by rememberUpdatedState(::take)
    var onScreen by remember { mutableStateOf(false) }
    if (keys != null) {
        DisposableEffect(keys, onScreen) {
            keys.shutter = if (onScreen) ({ currentTake() }) else null
            onDispose { keys.shutter = null }
        }
    }
    AndroidView(
        factory = { PreviewView(it).apply { this.controller = controller } },
        modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(16.dp))
            .onMostlyVisible { onScreen = it },
    )
    Button(
        onClick = ::take,
        enabled = shutter.camera == CameraStart.READY && !shutter.busy,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(56.dp),
    ) {
        Text(
            when (shutter.camera) {
                CameraStart.STARTING -> "Kamera startet …"
                CameraStart.UNAVAILABLE -> "Kamera nicht verfügbar"
                CameraStart.READY -> if (shutter.busy) "Speichere …" else "Foto aufnehmen"
            },
        )
    }
    if (shutter.camera == CameraStart.UNAVAILABLE) {
        // A new ProofCamera starts CameraX again.
        Text("Zurück und den Nachweis neu öffnen startet sie noch einmal.", Modifier.padding(top = 6.dp), color = Avl.colors.muted, fontSize = 13.sp)
    }
}

internal enum class CameraStart { STARTING, READY, UNAVAILABLE }

/**
 * One photo at a time, and only with a ready camera: before that CameraX throws instead of calling
 * back, and the app died in the alarm (2026-12-24). Button and volume keys both come through here.
 */
internal class PhotoShutter {
    var camera by mutableStateOf(CameraStart.STARTING)
    var busy by mutableStateOf(false)
        private set

    fun release(onFailed: (Exception) -> Unit, shoot: () -> Unit) {
        if (busy || camera != CameraStart.READY) return
        busy = true
        try {
            shoot()
        } catch (e: RuntimeException) {
            busy = false
            onFailed(e)
        }
    }

    fun failed() {
        busy = false
    }
}

/** Tells whether at least half of this element is on screen, not scrolled away or clipped. */
internal fun Modifier.onMostlyVisible(onChange: (Boolean) -> Unit): Modifier = onGloballyPositioned { layout ->
    val height = layout.size.height
    onChange(height > 0 && layout.boundsInWindow().height * 2 >= height)
}
