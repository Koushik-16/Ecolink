package com.example.ecolink.ui.calls

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.calls.NO_CALLS
import com.example.ecolink.core.CallInput
import com.example.ecolink.ui.BackBar
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class RemoteCallsViewModel @Inject constructor(
    private val center: CallCenter,
    saved: SavedStateHandle,
) : ViewModel() {
    val deviceId: String = checkNotNull(saved["id"])
    val calls = center.others
    val books = center.books
    fun send(input: CallInput) {
        center.send(deviceId, input)
    }
}

/** Calls of a connected phone. */
@Composable
fun RemoteCallsScreen(onClose: () -> Unit, model: RemoteCallsViewModel = hiltViewModel()) {
    val calls by model.calls.collectAsStateWithLifecycle()
    val books by model.books.collectAsStateWithLifecycle()
    Scaffold(topBar = { BackBar(stringResource(R.string.device_calls), onClose) }) { insets ->
        CallScreen(
            calls = calls[model.deviceId] ?: NO_CALLS,
            book = books[model.deviceId],
            initialNumber = "",
            onInput = model::send,
            modifier = Modifier.fillMaxSize().padding(insets),
        )
    }
}
