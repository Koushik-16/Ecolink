package com.example.ecolink.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDate
import kotlinx.coroutines.delay

/**
 * Something Android does not announce, such as a permission. While it is visible it is read again and
 * again, because it can change next to the app: in another window or in the quick settings.
 */
@Composable
fun <T> live(everyMs: Long = 1000, onChange: () -> Unit = {}, read: () -> T): T {
    var value by remember { mutableStateOf(read()) }
    val reading by rememberUpdatedState(read)
    val changed by rememberUpdatedState(onChange)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val new = reading()
                if (new != value) {
                    value = new
                    changed()
                }
                delay(everyMs)
            }
        }
    }
    return value
}

/** Makes "Yesterday" correct after midnight, too. */
@Composable
internal fun today(): LocalDate = live(everyMs = 30_000) { LocalDate.now() }
