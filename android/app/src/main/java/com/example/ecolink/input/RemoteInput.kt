package com.example.ecolink.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.accessibilityservice.InputMethod
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Path
import android.media.AudioManager
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PointerInput
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Lets the PC control this device, but only while the user shares the screen with it. */
@Singleton
class RemoteInput @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val streams: StreamCenter,
) : Feature {
    @Volatile
    private var service: RemoteInputService? = null

    /** False in the edition for Google Play, which does not contain the service. */
    val isOffered: Boolean = try {
        context.packageManager.getServiceInfo(
            ComponentName(context, RemoteInputService::class.java), PackageManager.ComponentInfoFlags.of(0),
        )
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    val isAllowed: Boolean get() = service != null

    /** The device that has touched the screen last. */
    @Volatile
    private var toucher = ""

    init {
        backgroundScope(Dispatchers.Default, "RemoteInput").launch {
            streams.running.map { StreamKey(toucher, StreamKind.SCREEN) in it }.distinctUntilChanged()
                .collect { isShared -> if (!isShared) release() }
        }
    }

    override val abilities: Set<String> get() = if (isAllowed) setOf("input", "live_touch") else emptySet()

    fun attach(new: RemoteInputService?) {
        service = new
        link.refreshAbilities()
    }

    override fun onEvent(event: NodeEvent) {
        val input = ((event as? NodeEvent.Message)?.message as? FeatureMessage.PointerInput)?.v1 ?: return
        if (StreamKey(event.deviceId, StreamKind.SCREEN) !in streams.running.value) return
        val target = service ?: return
        toucher = event.deviceId
        target.mainExecutor.execute { target.run(input) }
    }

    override fun onLost(deviceId: String) {
        if (deviceId == toucher) release()
    }

    /** Nobody would lift the finger any more. */
    private fun release() {
        service?.let { it.mainExecutor.execute(it::release) }
    }
}

/** Android starts this once the user has turned it on in the accessibility settings. Main thread only. */
@AndroidEntryPoint
class RemoteInputService : AccessibilityService() {
    @Inject lateinit var input: RemoteInput

    private val waiting = ArrayDeque<GestureDescription>()
    private var isBusy = false
    private val live = LiveTouch()

    /** The part of a live touch that Android has repeated last. */
    private var stroke: StrokeDescription? = null

    private val callback = object : GestureResultCallback() {
        override fun onCompleted(gesture: GestureDescription?) = next()

        override fun onCancelled(gesture: GestureDescription?) {
            live.cancelled()
            next()
        }
    }

    override fun onServiceConnected() = input.attach(this)

    override fun onDestroy() {
        input.attach(null)
        super.onDestroy()
    }

    // Nothing on the screen is read.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    fun run(input: PointerInput) {
        when (input.action) {
            "touch_down", "touch_move", "touch_up", "touch_cancel" -> {
                live.add(input.action, input.x, input.y, input.durationMs.toLong())
                if (!isBusy) next()
            }
            "tap" -> touch(input, duration = 40)
            "long_press" -> touch(input, duration = 700)
            "swipe", "scroll" -> touch(input, input.durationMs.toLong().coerceIn(40, 5000), moves = true)
            "text" -> type(input.text)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "power_menu" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "lock" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            "volume_up" -> changeVolume(AudioManager.ADJUST_RAISE)
            "volume_down" -> changeVolume(AudioManager.ADJUST_LOWER)
            "volume_mute" -> changeVolume(AudioManager.ADJUST_TOGGLE_MUTE)
        }
    }

    private fun changeVolume(direction: Int) = getSystemService(AudioManager::class.java)
        .adjustSuggestedStreamVolume(direction, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)

    private fun touch(input: PointerInput, duration: Long, moves: Boolean = false) {
        val path = if (moves) path(input.x, input.y, input.toX, input.toY) else path(input.x, input.y, input.x, input.y)
        // Old movements are useless when the device cannot keep up.
        if (waiting.size >= MAX_WAITING || live.isActive) return
        waiting += GestureDescription.Builder().addStroke(StrokeDescription(path, 0, duration)).build()
        if (!isBusy) next()
    }

    private fun path(x: Float, y: Float, toX: Float, toY: Float): Path {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        fun across(part: Float) = part.coerceIn(0f, 1f) * (bounds.width() - 1)
        fun down(part: Float) = part.coerceIn(0f, 1f) * (bounds.height() - 1)
        return Path().apply {
            moveTo(across(x), down(y))
            if (x != toX || y != toY) lineTo(across(toX), down(toY))
        }
    }

    /** The finger of the other device is no longer there. */
    fun release() {
        live.release()
        if (!isBusy) next()
    }

    /** Continues a live touch. Returns whether something is under way now. */
    private fun continueTouch(): Boolean {
        val step = live.next() ?: return false
        val path = path(step.fromX, step.fromY, step.toX, step.toY)
        val before = stroke
        val next = if (step.isFirst || before == null) {
            StrokeDescription(path, 0, step.durationMs, !step.isLast)
        } else {
            before.continueStroke(path, 0, step.durationMs, !step.isLast)
        }
        stroke = next.takeIf { !step.isLast }
        val isUnderWay = dispatchGesture(GestureDescription.Builder().addStroke(next).build(), callback, null)
        if (!isUnderWay) live.cancelled()
        return isUnderWay
    }

    /** A new gesture would cancel the running one, so they wait for each other. */
    private fun next() {
        isBusy = continueTouch()
        if (isBusy || live.isActive) return
        while (true) {
            val gesture = waiting.removeFirstOrNull()
            isBusy = gesture != null && dispatchGesture(gesture, callback, null)
            if (isBusy || gesture == null) return
        }
    }

    private fun type(text: String) {
        val method: InputMethod = inputMethod ?: return
        val field = method.currentInputConnection ?: return
        when (text) {
            "\b" -> {
                val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)
                field.sendKeyEvent(down)
                field.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
            }
            "\n" -> {
                val options = method.currentInputEditorInfo?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                val hasAction = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
                if (hasAction && options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
                    field.performEditorAction(action)
                } else {
                    field.commitText("\n", 1, null)
                }
            }
            else -> field.commitText(text.take(MAX_TEXT), 1, null)
        }
    }

    private companion object {
        const val MAX_WAITING = 20
        const val MAX_TEXT = 1000
    }
}
