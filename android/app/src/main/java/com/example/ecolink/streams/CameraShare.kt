package com.example.ecolink.streams

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState as OpenState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.example.ecolink.R
import com.example.ecolink.core.CameraCapture
import com.example.ecolink.core.CameraLens
import com.example.ecolink.core.CameraOptions
import com.example.ecolink.core.CameraPoint
import com.example.ecolink.core.CameraState
import com.example.ecolink.core.StreamOptions
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executor
import kotlin.math.roundToInt

val USUAL_CAMERA = CameraOptions(
    front = false, zoom = 1f, torch = false, cameraId = "", exposure = 0f, focus = null, flash = "", whiteBalance = "",
)

/** Where a point of the picture as people see it is in the picture of the camera, which is [rotation] degrees behind. */
fun unturned(point: CameraPoint, rotation: Int): CameraPoint = when (rotation) {
    90 -> CameraPoint(point.y, 1 - point.x)
    180 -> CameraPoint(1 - point.x, 1 - point.y)
    270 -> CameraPoint(1 - point.y, point.x)
    else -> point
}

/** The names of the protocol. */
private val WHITE_BALANCES = mapOf(
    "auto" to CameraMetadata.CONTROL_AWB_MODE_AUTO,
    "daylight" to CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT,
    "cloudy" to CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
    "incandescent" to CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT,
    "fluorescent" to CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT,
)

/** What a [CameraShare] needs from the rest of the app. */
interface CameraHost {
    /** Tells the other device what the camera can do and does now. */
    fun tell(state: CameraState)

    /** A photo or video is complete. */
    fun save(file: File)

    /** The microphone is allowed, and no call needs it. */
    val canRecordSound: Boolean
}

/** Sends the camera picture, and takes photos and videos. Create and use on the main thread. */
@OptIn(ExperimentalCamera2Interop::class)
class CameraShare(
    private val context: Context,
    private val owner: LifecycleOwner,
    private var options: StreamOptions,
    private val host: CameraHost,
    private val target: StreamTarget,
    private val open: OpenStream,
    private val onEnded: () -> Unit,
) : Share {
    private val thread = HandlerThread("camera", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val worker = Executor { handler.post(it) }
    private val chosen = ChosenEncoder.find(options.codecs) ?: throw IOException("No common video codec")
    private val fps = (options.maxFps.toInt().takeIf { it > 0 } ?: 30).coerceAtMost(30)
    private val settings get() = options.camera ?: USUAL_CAMERA
    private var provider: ProcessCameraProvider? = null
    private var bound = emptyList<UseCase>()
    private var camera: Camera? = null
    private var photo: ImageCapture? = null
    private var recording: Recording? = null
    private var recordingSince = 0L
    private var focus: CameraPoint? = null
    private var problem = ""
    private var stopped = false

    @Volatile
    private var rotation = 0

    /** The one whose picture is sent. Changed only on the worker. */
    @Volatile
    private var encoder: VideoEncoder? = null

    /** The camera opens later than it is chosen, and another app may have it. */
    private val opening = Observer<OpenState> { state ->
        val error = state.error?.code ?: return@Observer
        Log.w(TAG, "The camera does not open: $error")
        report(
            when (error) {
                OpenState.ERROR_CAMERA_IN_USE, OpenState.ERROR_MAX_CAMERAS_IN_USE -> R.string.camera_problem_used
                OpenState.ERROR_CAMERA_DISABLED, OpenState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> R.string.camera_problem_blocked
                else -> R.string.camera_problem_failed
            }
        )
    }

    private val orientation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            val turned = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
            for (use in bound) when (use) {
                is Preview -> use.targetRotation = turned
                is ImageCapture -> use.targetRotation = turned
                is VideoCapture<*> -> use.targetRotation = turned
            }
        }
    }

    init {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                provider = future.get()
                bind()
                orientation.enable()
            } catch (e: Exception) {
                fail(e)
            }
        }, context.mainExecutor)
    }

    override fun keyFrame() {
        encoder?.requestKeyFrame()
    }

    override fun change(state: StreamState) {
        val old = options
        options = state.options
        if (provider == null) return
        val before = old.camera ?: USUAL_CAMERA
        val isOther = before.front != settings.front || before.cameraId != settings.cameraId
        val isSame = !isOther && old.maxSize == options.maxSize && old.bitrateKbps == options.bitrateKbps
        problem = ""
        if (!isSame && recording != null) {
            // Another camera would end the video.
            options = old
            return report(R.string.camera_problem_recording)
        }
        try {
            if (isSame) applySettings() else bind()
            report()
        } catch (e: RuntimeException) {
            Log.w(TAG, "The camera does not accept this", e)
            if (isSame) return report(R.string.camera_problem_failed)
            // The picture goes on as before.
            options = old
            try {
                bind()
                report(R.string.camera_problem_failed)
            } catch (again: RuntimeException) {
                fail(again)
            }
        }
    }

    fun capture(wish: CameraCapture) {
        problem = ""
        try {
            when (wish.action) {
                "photo" -> takePhoto()
                "start_video" -> startVideo(wish.sound)
                "stop_video" -> recording?.stop()
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "The camera could not ${wish.action}", e)
            report(R.string.camera_problem_failed)
        }
    }

    override fun stop() {
        stopped = true
        orientation.disable()
        // The part recorded so far is still sent.
        recording?.stop()
        camera?.cameraInfo?.cameraState?.removeObserver(opening)
        provider?.unbind(*bound.toTypedArray())
        handler.post { encoder?.release() }
        handler.post { handler.post { handler.post { thread.quitSafely() } } }
    }

    // ---- The camera ----

    private val CameraInfo.id: String get() = Camera2CameraInfo.from(this).cameraId

    /** The chosen camera, or the first on the wanted side. Some tablets have only one. */
    private fun wanted(all: List<CameraInfo>): CameraInfo? {
        val side = if (settings.front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        return all.find { settings.cameraId.isNotEmpty() && it.id == settings.cameraId } ?: all.find { it.lensFacing == side }
    }

    /** Opens the wanted camera. Photos get their full size only while no video is possible. */
    private fun bind(video: VideoCapture<Recorder>? = null) {
        val provider = provider ?: return
        val cameras = provider.availableCameraInfos
        val wanted = wanted(cameras)
        if (wanted == null) problem = context.getString(R.string.camera_problem_missing)
        val info = wanted ?: cameras.firstOrNull() ?: throw IllegalStateException("There is no camera")
        val side = options.maxSize.toInt().takeIf { it > 0 } ?: 1920
        val rotation = bound.filterIsInstance<Preview>().firstOrNull()?.targetRotation ?: Surface.ROTATION_0
        val preview = Preview.Builder()
            .setTargetFrameRate(Range(minOf(15, fps), fps))
            .setTargetRotation(rotation)
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(
                        Size(side, side * 9 / 16),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
                ).build()
            )
            .build()
        preview.setSurfaceProvider(worker, ::encode)
        val image = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetRotation(rotation).build()
        video?.targetRotation = rotation
        camera?.cameraInfo?.cameraState?.removeObserver(opening)
        provider.unbind(*bound.toTypedArray())
        bound = emptyList()
        focus = null
        // Not every camera can do everything at once.
        val choices = listOf(listOfNotNull(preview, image, video), listOfNotNull(preview, video)).distinct()
        val uses = choices.firstOrNull { uses ->
            try {
                camera = provider.bindToLifecycle(owner, info.cameraSelector, *uses.toTypedArray())
                true
            } catch (e: IllegalArgumentException) {
                Log.i(TAG, "Not possible at once: ${e.message}")
                false
            }
        } ?: throw IllegalStateException("The camera cannot be used")
        bound = uses
        photo = image.takeIf { it in uses }
        applySettings()
        camera?.cameraInfo?.cameraState?.observe(owner, opening)
        report()
    }

    @SuppressLint("RestrictedApi")
    private fun applySettings() {
        val camera = camera ?: return
        val (info, control) = camera.cameraInfo to camera.cameraControl
        val zoom = info.zoomState.value
        if (zoom != null && settings.zoom > 0) {
            control.setZoomRatio(settings.zoom.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
        }
        if (info.hasFlashUnit()) control.enableTorch(settings.torch)
        photo?.flashMode = when (settings.flash) {
            "on" -> ImageCapture.FLASH_MODE_ON
            "auto" -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        val exposure = info.exposureState
        if (exposure.isExposureCompensationSupported) {
            val range = exposure.exposureCompensationRange
            val index = (settings.exposure / exposure.exposureCompensationStep.toFloat()).roundToInt()
            control.setExposureCompensationIndex(index.coerceIn(range.lower, range.upper))
        }
        val balance = WHITE_BALANCES[settings.whiteBalance.ifEmpty { "auto" }] ?: CameraMetadata.CONTROL_AWB_MODE_AUTO
        val request = CaptureRequestOptions.Builder()
        if (balance != CameraMetadata.CONTROL_AWB_MODE_AUTO) {
            request.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, balance)
        }
        Camera2CameraControl.from(control).setCaptureRequestOptions(request.build())
        if (settings.focus != focus) {
            focus = settings.focus
            focusOn(focus)
        }
    }

    private fun focusOn(wanted: CameraPoint?) {
        val camera = camera ?: return
        val preview = bound.filterIsInstance<Preview>().firstOrNull() ?: return
        if (wanted == null) {
            camera.cameraControl.cancelFocusAndMetering()
            return
        }
        val at = unturned(wanted, rotation)
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f, preview)
            .createPoint(at.x.coerceIn(0f, 1f), at.y.coerceIn(0f, 1f))
        val action = FocusMeteringAction.Builder(point).build()
        if (camera.cameraInfo.isFocusMeteringSupported(action)) camera.cameraControl.startFocusAndMetering(action)
    }

    /** Called on the worker for every new camera, which then draws into a new encoder. */
    private fun encode(request: SurfaceRequest) {
        val (width, height) = request.resolution.let { it.width to it.height }
        var current: VideoEncoder? = null
        var shown = -1
        request.setTransformationInfoListener(worker) { info ->
            if (info.rotationDegrees == shown || stopped) return@setTransformationInfoListener
            shown = info.rotationDegrees
            rotation = shown
            try {
                val openSame = { open(videoInfo(chosen.mime, width, height, rotation)) }
                val sender = openSame()
                val running = current
                if (running != null) {
                    running.switchTo(sender)
                } else {
                    // Only after the new stream is open, because the receiver closes when none is left.
                    // The old camera draws until it has closed, so its encoder is released later.
                    encoder?.retire()
                    val rate = bitrate(options, chosen.mime, width, height, fps)
                    val new = VideoEncoder(chosen, width, height, fps, rate, handler, sender, target, openSame, onEnded)
                    current = new
                    encoder = new
                    request.provideSurface(new.surface, worker) { new.release() }
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    // ---- Photos and videos ----

    private fun newFile(name: String, ending: String): File {
        val folder = File(context.cacheDir, "capture").apply { mkdirs() }
        val yesterday = System.currentTimeMillis() - DAY_MS
        folder.listFiles().orEmpty().filter { it.lastModified() < yesterday }.forEach(File::delete)
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss.SSS"))
        return File(folder, "$name $time.$ending")
    }

    private fun takePhoto() {
        val capture = photo ?: return report(R.string.camera_problem_photo)
        val file = newFile("Photo", "jpg")
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(), context.mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) = host.save(file)

                override fun onError(e: ImageCaptureException) {
                    Log.w(TAG, "The photo failed", e)
                    file.delete()
                    if (!stopped) report(R.string.camera_problem_failed)
                }
            },
        )
    }

    @SuppressLint("MissingPermission") // The host has checked it.
    private fun startVideo(withSound: Boolean) {
        if (recording != null) return
        val quality = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD), FallbackStrategy.higherQualityOrLowerThan(Quality.SD),
        )
        val video = VideoCapture.withOutput(Recorder.Builder().setQualitySelector(quality).build())
        bind(video)
        val file = newFile("Video", "mp4")
        val pending = video.output.prepareRecording(context, FileOutputOptions.Builder(file).build())
        val hasSound = withSound && host.canRecordSound
        if (hasSound) pending.withAudioEnabled()
        recordingSince = System.currentTimeMillis()
        recording = pending.start(context.mainExecutor) { event ->
            if (event is VideoRecordEvent.Start) recordingSince = System.currentTimeMillis()
            if (event is VideoRecordEvent.Finalize) finished(event, file)
        }
        if (withSound && !hasSound) report(R.string.camera_problem_silent) else report()
    }

    private fun finished(event: VideoRecordEvent.Finalize, file: File) {
        recording = null
        // Most errors only mean that the video ended early.
        val isEmpty = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA || file.length() == 0L
        if (event.hasError()) Log.w(TAG, "The video ended with error ${event.error}", event.cause)
        if (isEmpty) file.delete() else host.save(file)
        if (stopped) return
        try {
            bind()
            if (isEmpty) report(R.string.camera_problem_failed)
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    // ---- What the other device sees ----

    private fun report(@StringRes what: Int) {
        problem = context.getString(what)
        report()
    }

    private fun report() {
        val camera = camera ?: return
        if (stopped) return
        val exposure = camera.cameraInfo.exposureState
        val step = exposure.exposureCompensationStep.toFloat()
        val canExpose = exposure.isExposureCompensationSupported
        val modes = Camera2CameraInfo.from(camera.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)
        host.tell(
            CameraState(
                cameras = lenses(provider?.availableCameraInfos.orEmpty()),
                cameraId = camera.cameraInfo.id,
                minExposure = if (canExpose) exposure.exposureCompensationRange.lower * step else 0f,
                maxExposure = if (canExpose) exposure.exposureCompensationRange.upper * step else 0f,
                exposureStep = if (canExpose) step else 0f,
                whiteBalances = WHITE_BALANCES.filterValues { it in modes }.keys.toList(),
                canRecord = true,
                recordingMs = if (recording == null) null else (System.currentTimeMillis() - recordingSince).coerceAtLeast(0).toULong(),
                options = settings.copy(
                    front = camera.cameraInfo.lensFacing == CameraSelector.LENS_FACING_FRONT, cameraId = camera.cameraInfo.id,
                ),
                problem = problem,
            )
        )
    }

    private fun lenses(infos: List<CameraInfo>): List<CameraLens> {
        val count = mutableMapOf<String, Int>()
        return infos.map { info ->
            val (facing, name) = when (info.lensFacing) {
                CameraSelector.LENS_FACING_FRONT -> "front" to R.string.camera_front
                CameraSelector.LENS_FACING_BACK -> "back" to R.string.camera_back
                else -> "external" to R.string.camera_external
            }
            val number = count.merge(facing, 1, Int::plus) ?: 1
            val zoom = info.zoomState.value
            CameraLens(
                id = info.id, facing = facing, torch = info.hasFlashUnit(),
                name = context.getString(name) + if (number > 1) " $number" else "",
                minZoom = zoom?.minZoomRatio ?: 1f, maxZoom = zoom?.maxZoomRatio ?: 1f,
            )
        }
    }

    private fun fail(e: Exception) {
        Log.w(TAG, "Sharing the camera failed", e)
        onEnded()
    }

    private companion object {
        const val TAG = "CameraShare"
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
