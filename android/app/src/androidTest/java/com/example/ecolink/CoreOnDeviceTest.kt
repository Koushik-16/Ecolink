package com.example.ecolink

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ecolink.core.DeviceInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeConfig
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NodeListener
import com.example.ecolink.core.checkWakeCall
import com.example.ecolink.core.generateIdentity
import com.example.ecolink.link.KeystoreBox
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks what unit tests cannot: the native core and the hardware key store. */
@RunWith(AndroidJUnit4::class)
class CoreOnDeviceTest {
    private class Device(name: String, kind: DeviceKind) : NodeListener {
        val identity = generateIdentity()
        private val events = LinkedBlockingQueue<NodeEvent>()

        // Loopback needs no local network permission.
        val node = Node.start(
            NodeConfig(
                DeviceInfo(name, kind, "Test", "1"), 0u, "127.0.0.1",
                discovery = false, wakeMacs = emptyList(), features = emptyList(),
                receiveFolder = null,
            ),
            identity, emptyList(), this,
        )

        override fun onEvent(event: NodeEvent) {
            events.add(event)
        }

        inline fun <reified T : NodeEvent> await(): T = awaitWhere { it is T } as T

        fun awaitWhere(matches: (NodeEvent) -> Boolean): NodeEvent {
            while (true) {
                val event = events.poll(15, TimeUnit.SECONDS) ?: error("The event did not come")
                if (matches(event)) return event
            }
        }
    }

    @Test
    fun devicesPairAndCallEachOther() {
        val pc = Device("Desk", DeviceKind.PC)
        val phone = Device("Pocket", DeviceKind.PHONE)
        try {
            val desk = phone.node.pair(pc.node.showCode(60_000u).text)
            assertEquals("Desk", desk.name)
            pc.await<NodeEvent.SessionUp>()

            val call = pc.node.wake(phone.node.deviceId())
            assertTrue(call.connected)
            assertEquals(desk.deviceId, phone.await<NodeEvent.WakeUp>().deviceId)
            assertEquals(desk.deviceId, checkWakeCall(phone.identity, listOf(desk), call.advertisement))
        } finally {
            phone.node.stop()
            pc.node.stop()
        }
    }

    @Test
    fun keysAreProtectedByTheDevice() {
        val box = KeystoreBox(InstrumentationRegistry.getInstrumentation().targetContext)
        val secret = generateIdentity()
        val sealed = box.seal(secret)
        assertFalse(sealed.toList().windowed(secret.size).any { it == secret.toList() })
        assertArrayEquals(secret, box.open(sealed))
        sealed[sealed.lastIndex] = (sealed.last() + 1).toByte()
        assertNull(box.open(sealed))
    }
}
