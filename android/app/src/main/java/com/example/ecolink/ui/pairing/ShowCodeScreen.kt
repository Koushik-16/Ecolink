package com.example.ecolink.ui.pairing

import android.os.SystemClock
import android.text.format.DateUtils
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.explanation
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.windowHeight
import com.example.ecolink.ui.theme.BrandGradient
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface CodeState {
    data object Loading : CodeState
    data class Shown(val image: ImageBitmap, val secondsLeft: Long) : CodeState
    data object Expired : CodeState
    data class Failed(@param:StringRes val message: Int) : CodeState
    data object Paired : CodeState
}

@HiltViewModel
class ShowCodeViewModel @Inject constructor(private val link: LinkManager) : ViewModel() {
    private val _state = MutableStateFlow<CodeState>(CodeState.Loading)
    val state = _state.asStateFlow()
    private var countdown: Job? = null

    init {
        viewModelScope.launch {
            link.paired.first()
            countdown?.cancel()
            _state.value = CodeState.Paired
        }
        viewModelScope.launch {
            link.codeClosed.collect {
                countdown?.cancel()
                _state.value = CodeState.Expired
            }
        }
        newCode()
    }

    fun newCode() {
        countdown?.cancel()
        _state.value = CodeState.Loading
        countdown = viewModelScope.launch {
            try {
                val code = link.showCode(VALID_MS)
                val end = SystemClock.elapsedRealtime() + VALID_MS
                val image = qrMatrix(code.text).toBitmap().asImageBitmap()
                while (true) {
                    val left = end - SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    _state.value = CodeState.Shown(image, (left + 999) / 1000)
                    delay(1000)
                }
                _state.value = CodeState.Expired
            } catch (e: CoreException) {
                _state.value = CodeState.Failed(e.explanation)
            }
        }
    }

    override fun onCleared() {
        link.hideCode()
    }

    private companion object {
        const val VALID_MS = 2 * 60 * 1000L
    }
}

@Composable
fun ShowCodeScreen(onClose: () -> Unit, model: ShowCodeViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(state) { if (state == CodeState.Paired) onClose() }
    // Whoever sees the code can pair, so it stays out of screenshots, recordings and mirrored screens.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    Scaffold(topBar = { BackBar(stringResource(R.string.show_title), onClose) }) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .pageWidth(if (isShort) 720.dp else 480.dp)
                .padding(if (isNarrow || isShort) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            when (val current = state) {
                CodeState.Loading, CodeState.Paired -> CircularProgressIndicator()
                is CodeState.Shown -> ShownCode(current)
                CodeState.Expired -> Retry(R.string.show_expired, model::newCode)
                is CodeState.Failed -> Retry(current.message, model::newCode)
            }
        }
    }
}

@Composable
internal fun ShownCode(code: CodeState.Shown) {
    val short = isShort
    // The whole code has to be visible at once.
    val largest = (windowHeight - if (short) 150.dp else 300.dp).coerceIn(180.dp, 440.dp)
    val image: @Composable () -> Unit = {
        // Always dark on white, because not every scanner reads inverted codes.
        Image(
            bitmap = code.image,
            contentDescription = stringResource(R.string.show_image),
            filterQuality = FilterQuality.None,
            modifier = Modifier.widthIn(max = largest).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large)
                .background(Color.White).padding(8.dp),
        )
    }
    val time: @Composable () -> Unit = {
        Text(
            stringResource(R.string.show_time_left, DateUtils.formatElapsedTime(code.secondsLeft)),
            style = MaterialTheme.typography.titleMedium, color = Color.White,
        )
        LinearProgressIndicator(
            progress = { code.secondsLeft / 120f }, modifier = Modifier.fillMaxWidth(),
            color = Color.White, trackColor = Color.White.copy(alpha = 0.3f), drawStopIndicator = {},
        )
    }
    val card = Modifier.clip(MaterialTheme.shapes.extraLarge).background(BrandGradient).padding(20.dp)
    if (short) {
        Row(card, Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
            image()
            Column(
                Modifier.weight(1f), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally,
            ) {
                time()
                Text(stringResource(R.string.show_hint), textAlign = TextAlign.Center, color = Color.White)
            }
        }
        return
    }
    Column(card, Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        image()
        time()
    }
    Text(
        stringResource(R.string.show_hint), textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Retry(@StringRes message: Int, onRetry: () -> Unit) {
    EmptyState(R.drawable.ic_qr, message)
    Button(onClick = onRetry) { Text(stringResource(R.string.show_new)) }
}
