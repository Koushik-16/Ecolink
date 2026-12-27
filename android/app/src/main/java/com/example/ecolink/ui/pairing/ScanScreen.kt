package com.example.ecolink.ui.pairing

import android.Manifest
import android.util.Size
import androidx.annotation.StringRes
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.OfferPreview
import com.example.ecolink.core.inspectCode
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.live
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.explanation
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.setup.rememberPermissionRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ScanState {
    /** [error] explains why the previous code did not work. */
    data class Scanning(@param:StringRes val error: Int? = null) : ScanState
    data class Confirm(val code: String, val offer: OfferPreview) : ScanState
    data object Pairing : ScanState
    data object Done : ScanState
}

@HiltViewModel
class ScanViewModel @Inject constructor(private val link: LinkManager) : ViewModel() {
    private val _state = MutableStateFlow<ScanState>(ScanState.Scanning())
    val state = _state.asStateFlow()

    // The camera reports the same code many times per second.
    private var refusedCode: String? = null

    fun onCode(code: String) {
        if (_state.value !is ScanState.Scanning || code == refusedCode) return
        _state.value = try {
            ScanState.Confirm(code, inspectCode(code))
        } catch (e: CoreException) {
            refuse(code, e)
        }
    }

    /** Pasting is deliberate, so a refused code may be tried again. */
    fun onPastedCode(code: String) {
        refusedCode = null
        onCode(code)
    }

    fun confirm() {
        val confirmed = _state.value as? ScanState.Confirm ?: return
        _state.value = ScanState.Pairing
        viewModelScope.launch {
            _state.value = try {
                link.pair(confirmed.code)
                ScanState.Done
            } catch (e: CoreException) {
                refuse(confirmed.code, e)
            }
        }
    }

    fun cancel() {
        val confirmed = _state.value as? ScanState.Confirm ?: return
        refusedCode = confirmed.code
        _state.value = ScanState.Scanning()
    }

    private fun refuse(code: String, e: CoreException): ScanState {
        // After a network problem the same code can work on the next try.
        refusedCode = code.takeUnless { e is CoreException.Unreachable }
        return ScanState.Scanning(e.explanation)
    }
}

@Composable
fun ScanScreen(onClose: () -> Unit, model: ScanViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(state) { if (state == ScanState.Done) onClose() }

    val context = LocalContext.current
    val hasCamera = live { context.isGranted(Manifest.permission.CAMERA) }
    val askCamera = rememberPermissionRequest(Manifest.permission.CAMERA) {}
    var pasting by remember { mutableStateOf(false) }

    Scaffold(topBar = { BackBar(stringResource(R.string.scan_title), onClose) }) { insets ->
        val camera: @Composable (Modifier) -> Unit = { size ->
            Box(
                modifier = size.padding(horizontal = 16.dp)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    state is ScanState.Pairing || state is ScanState.Done -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.scan_pairing))
                    }
                    hasCamera -> {
                        QrCamera(model::onCode)
                        ViewFinder()
                    }
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyState(R.drawable.ic_camera, R.string.scan_camera_needed)
                        Button(onClick = askCamera) {
                            Text(stringResource(R.string.scan_camera_allow))
                        }
                    }
                }
            }
        }
        val texts: @Composable () -> Unit = {
            val error = (state as? ScanState.Scanning)?.error
            Text(
                text = stringResource(error ?: R.string.scan_hint),
                color = if (error != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(start = 24.dp, top = 20.dp, end = 24.dp),
            )
            TextButton(onClick = { pasting = true }, modifier = Modifier.padding(8.dp)) {
                Text(stringResource(R.string.scan_type))
            }
        }
        if (isShort) {
            Row(Modifier.fillMaxSize().padding(insets).padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                camera(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(260.dp), horizontalAlignment = Alignment.CenterHorizontally) { texts() }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(insets), horizontalAlignment = Alignment.CenterHorizontally) {
                camera(Modifier.weight(1f).fillMaxWidth())
                texts()
            }
        }
    }

    (state as? ScanState.Confirm)?.let {
        ConfirmDialog(it.offer.deviceName, model::confirm, model::cancel)
    }
    if (pasting) {
        PasteDialog(
            onCode = {
                pasting = false
                model.onPastedCode(it)
            },
            onDismiss = { pasting = false },
        )
    }
}

@Composable
private fun ConfirmDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.scan_confirm_title, name)) },
        text = { Text(stringResource(R.string.scan_confirm_text)) },
        confirmButton = {
            Button(onClick = onConfirm) { Text(stringResource(R.string.scan_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PasteDialog(onCode: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.scan_type)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.scan_paste_label)) },
                maxLines = 4,
            )
        },
        confirmButton = {
            TextButton(onClick = { onCode(text) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.scan_paste_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Four corners that show where to hold the code. */
@Composable
private fun ViewFinder() {
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width, size.height) * 0.62f
        val left = (size.width - side) / 2
        val top = (size.height - side) / 2
        val arm = side * 0.2f
        val round = 28.dp.toPx()
        val corner = Path().apply {
            moveTo(0f, arm)
            lineTo(0f, round)
            quadraticTo(0f, 0f, round, 0f)
            lineTo(arm, 0f)
        }
        for (turn in 0..3) {
            withTransform({
                translate(left, top)
                rotate(turn * 90f, Offset(side / 2, side / 2))
            }) { drawPath(corner, Color.White, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round)) }
        }
    }
}

@Composable
private fun QrCamera(onCode: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember {
        LifecycleCameraController(context).apply {
            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            imageAnalysisResolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1280, 720),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                    )
                )
                .build()
        }
    }
    DisposableEffect(controller, owner) {
        val worker = Executors.newSingleThreadExecutor()
        controller.setImageAnalysisAnalyzer(worker, QrAnalyzer { code ->
            context.mainExecutor.execute { onCode(code) }
        })
        controller.bindToLifecycle(owner)
        onDispose {
            controller.unbind()
            controller.clearImageAnalysisAnalyzer()
            worker.shutdown()
        }
    }
    AndroidView(
        factory = { PreviewView(it).apply { this.controller = controller } },
        modifier = Modifier.fillMaxSize(),
    )
}

private class QrAnalyzer(private val onCode: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QrReader()

    override fun analyze(image: ImageProxy) = image.use {
        val plane = it.planes[0]
        val bytes = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
        reader.read(bytes, plane.rowStride, it.width, it.height)?.let(onCode)
        Unit
    }
}
