package com.example.ecolink.remote

import com.example.ecolink.core.CommandInfo
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PointerInput
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Mouse, keyboard and commands of a connected PC. The PC decides what it allows. */
@Singleton
class PcRemote @Inject constructor(private val link: LinkManager) : Feature {
    private val _commands = MutableStateFlow(emptyMap<String, List<CommandInfo>>())

    /** What can be started on connected PCs, by device id. */
    val commands = _commands.asStateFlow()

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionDown -> _commands.update { it - event.deviceId }
            is NodeEvent.PeerRemoved -> _commands.update { it - event.deviceId }
            is NodeEvent.Message -> {
                val list = (event.message as? FeatureMessage.CommandList)?.v1 ?: return
                _commands.update { it + (event.deviceId to list.commands) }
            }
            else -> Unit
        }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("commands" in gone) _commands.update { it - deviceId }
    }

    fun run(deviceId: String, command: String): Boolean = link.send(deviceId, FeatureMessage.RunCommand(command))

    fun send(deviceId: String, input: PointerInput): Boolean = link.send(deviceId, FeatureMessage.PointerInput(input))
}
