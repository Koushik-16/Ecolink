package com.example.ecolink.calls

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.ecolink.MainActivity
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.Node
import com.example.ecolink.link.Feature
import com.example.ecolink.link.Front
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.ui.calls.CallBubble
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** A call to show: on which device it runs (null for this one), and what it is. */
data class ShownCall(val deviceId: String?, val calls: CallsInfo) {
    val call: CallInfo get() = calls.calls.find { it.state != "ringing" } ?: calls.calls.first()
}

/** The call for the card. Without the phone app role, the other phone app shows the own calls itself. */
fun shownCall(own: CallsInfo, others: Map<String, CallsInfo>): ShownCall? =
    if (own.isTalking && own.fullControl) ShownCall(null, own)
    else others.entries.firstOrNull { it.value.isTalking }?.let { ShownCall(it.key, it.value) }

/**
 * A small card with the running call that lies over other apps and can be moved. It
 * needs Android's permission to display over other apps, and keeps its place.
 */
@Singleton
class FloatingCall @Inject constructor(
    @ApplicationContext private val context: Context,
    private val center: CallCenter,
    private val front: Front,
) : Feature {
    private val scope = backgroundScope(Dispatchers.Main.immediate, "FloatingCall")
    private val windows = context.getSystemService(Service.WINDOW_SERVICE) as WindowManager
    private val preferences = context.getSharedPreferences("floating_call", Context.MODE_PRIVATE)
    private val shown = MutableStateFlow<ShownCall?>(null)
    private var isWatching = false
    private var window: Window? = null

    /** The user has closed the card for this call. */
    private val closedFor = MutableStateFlow<String?>(null)

    override fun onStart(node: Node) {
        if (isWatching) return
        isWatching = true
        scope.launch {
            combine(center.own, center.others, center.openScreens, closedFor) { own, others, screens, closed ->
                val call = shownCall(own, others)
                if (call == null && closed != null) closedFor.value = null
                call.takeIf { screens == 0 && it?.key != closed }
            }.distinctUntilChanged().collect(::show)
        }
    }

    private val ShownCall.key: String get() = "$deviceId/${call.id}"

    private fun show(call: ShownCall?) {
        shown.value = call ?: shown.value
        if (call == null) {
            window?.close()
            window = null
        } else if (window == null && front.isAllowed) {
            window = try {
                Window()
            } catch (e: RuntimeException) {
                Log.w("FloatingCall", "Android does not show the card", e)
                null
            }
        }
    }

    private fun open(call: ShownCall) {
        val intent = if (call.deviceId == null) CallActivity.intent(context) else MainActivity.calls(context, call.deviceId)
        context.startActivity(intent)
    }

    private inner class Window : LifecycleOwner, SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        private val place = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Never takes the keyboard, and everything around it can still be touched.
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = preferences.getInt(X, FIRST_PLACE)
            y = preferences.getInt(Y, FIRST_PLACE * 3)
        }

        private val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@Window)
            setViewTreeSavedStateRegistryOwner(this@Window)
            setContent {
                val now by shown.collectAsStateWithLifecycle()
                val call = now ?: return@setContent
                EcolinkTheme {
                    CallBubble(
                        call.calls, call.call,
                        onMove = { x, y -> move(x, y) },
                        onMoved = { preferences.edit { putInt(X, place.x); putInt(Y, place.y) } },
                        onInput = { if (call.deviceId == null) center.run(it) else center.send(call.deviceId, it) },
                        onOpen = { open(call) },
                        onClose = { closedFor.value = call.key },
                    )
                }
            }
        }

        // Compose keeps fractions, a window has whole pixels.
        private var restX = 0f
        private var restY = 0f

        init {
            saved.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            inside()
            windows.addView(view, place)
        }

        private fun move(x: Float, y: Float) {
            val (wholeX, wholeY) = (restX + x).roundToInt() to (restY + y).roundToInt()
            restX += x - wholeX
            restY += y - wholeY
            place.x += wholeX
            place.y += wholeY
            inside()
            windows.updateViewLayout(view, place)
        }

        /** The device may have been turned since the last call. */
        @SuppressLint("NewApi")
        private fun inside() {
            val bounds = windows.maximumWindowMetrics.bounds
            place.x = place.x.coerceIn(0, (bounds.width() - view.width.coerceAtLeast(FIRST_PLACE)).coerceAtLeast(0))
            place.y = place.y.coerceIn(0, (bounds.height() - view.height.coerceAtLeast(FIRST_PLACE)).coerceAtLeast(0))
        }

        fun close() {
            lifecycle.currentState = Lifecycle.State.DESTROYED
            windows.removeView(view)
        }
    }

    private companion object {
        const val X = "x"
        const val Y = "y"
        const val FIRST_PLACE = 60
    }
}
