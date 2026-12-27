package com.example.ecolink.remote

import android.app.PendingIntent
import android.content.Intent
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.DeviceTypes
import android.service.controls.actions.ControlAction
import android.service.controls.templates.StatelessTemplate
import com.example.ecolink.MainActivity
import com.example.ecolink.core.CommandInfo
import com.example.ecolink.link.LinkManager
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.Flow
import java.util.function.Consumer
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Shows the commands of the PC under Android's device controls. Android asks to unlock before one runs. */
@AndroidEntryPoint
class CommandControls : ControlsProviderService() {
    @Inject lateinit var link: LinkManager
    @Inject lateinit var remote: PcRemote
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun createPublisherForAllAvailable() = Flow.Publisher<Control> { subscriber ->
        val found = controls(remote.commands.value).values.map { Control.StatelessBuilder(it).build() }
        subscriber.onSubscribe(object : Flow.Subscription {
            private var isDone = false

            override fun request(count: Long) {
                if (isDone) return
                isDone = true
                found.forEach(subscriber::onNext)
                subscriber.onComplete()
            }

            override fun cancel() {
                isDone = true
            }
        })
    }

    override fun createPublisherFor(controlIds: List<String>) = Flow.Publisher<Control> { subscriber ->
        var job: Job? = null
        subscriber.onSubscribe(object : Flow.Subscription {
            // Android asks for an unlimited number.
            override fun request(count: Long) {
                if (job != null) return
                job = scope.launch {
                    combine(remote.commands, link.state) { commands, _ -> controls(commands) }.collect { known ->
                        for (id in controlIds) subscriber.onNext(known[id] ?: missing(id))
                    }
                }
            }

            override fun cancel() {
                job?.cancel()
            }
        })
    }

    override fun performControlAction(controlId: String, action: ControlAction, consumer: Consumer<Int>) {
        val sent = remote.run(controlId.substringBefore('/'), controlId.substringAfter('/'))
        consumer.accept(if (sent) ControlAction.RESPONSE_OK else ControlAction.RESPONSE_FAIL)
    }

    private fun controls(all: Map<String, List<CommandInfo>>): Map<String, Control> = buildMap {
        for ((device, commands) in all) {
            val name = link.state.value.devices.find { it.peer.deviceId == device }?.label.orEmpty()
            for (command in commands) {
                val id = "$device/${command.id}"
                put(id, control(id, command.name, name, Control.STATUS_OK))
            }
        }
    }

    /** The PC is away or has no longer this command. */
    private fun missing(id: String) = control(id, "", "", Control.STATUS_NOT_FOUND)

    private fun control(id: String, title: String, pc: String, status: Int): Control {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Control.StatefulBuilder(id, open)
            .setTitle(title).setSubtitle(pc).setStructure(pc)
            .setDeviceType(DeviceTypes.TYPE_ROUTINE)
            .setControlTemplate(StatelessTemplate(id))
            .setStatus(status)
            .build()
    }
}
