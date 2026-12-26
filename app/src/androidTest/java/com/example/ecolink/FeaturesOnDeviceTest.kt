package com.example.ecolink

import android.content.Context
import android.content.ContextWrapper
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ecolink.clipboard.ClipHistory
import com.example.ecolink.core.DeviceInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.FileHandle
import com.example.ecolink.core.FileProviderException
import com.example.ecolink.core.FileSource
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeConfig
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NodeListener
import com.example.ecolink.core.TransferState
import com.example.ecolink.core.generateIdentity
import com.example.ecolink.files.SharedFiles
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.history.Database
import com.example.ecolink.link.DeviceStore
import com.example.ecolink.link.KeystoreBox
import com.example.ecolink.link.receiveFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Parts that depend on Android itself. Never touches the installed app's own data. */
@RunWith(AndroidJUnit4::class)
class FeaturesOnDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var folder: File
    private lateinit var received: File

    @Before
    fun prepare() {
        val name = "test-${Random.nextInt(Int.MAX_VALUE)}"
        folder = File(app.cacheDir, name).apply { mkdirs() }
        received = File(receiveFolder, name)
    }

    @After
    fun cleanUp() {
        folder.deleteRecursively()
        received.deleteRecursively()
    }

    private inner class Device(name: String, kind: DeviceKind) : NodeListener, AutoCloseable {
        val events = LinkedBlockingQueue<NodeEvent>()
        val node = Node.start(
            NodeConfig(
                DeviceInfo(name, kind, "Test", "1"), 0u, "127.0.0.1", discovery = false,
                wakeMacs = emptyList(), features = emptyList(), receiveFolder = received.path,
            ),
            generateIdentity(), emptyList(), this,
        )

        override fun onEvent(event: NodeEvent) {
            events.add(event)
        }

        override fun close() = node.stop()
    }

    @Test
    fun aFileFromAContentHandleArrivesInDownloads() {
        val bytes = Random(1).nextBytes(20_000_000)
        val source = File(folder, "source").apply { writeBytes(bytes) }
        Device("Desk", DeviceKind.PC).use { pc ->
            Device("Pocket", DeviceKind.PHONE).use { phone ->
                pc.node.pair(phone.node.showCode(60_000u).text)
                val opened = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
                val handle = FileHandle.Descriptor(opened.detachFd())
                pc.node.sendFile(phone.node.deviceId(), FileSource(handle, "photo.jpg", 1_700_000_000_000))
                while (true) {
                    val event = phone.events.poll(20, TimeUnit.SECONDS) ?: error("nothing arrived")
                    val transfer = (event as? NodeEvent.Transfer)?.transfer ?: continue
                    assertFalse("${transfer.error}", transfer.state == TransferState.FAILED)
                    if (transfer.state != TransferState.DONE) continue
                    val file = File(checkNotNull(transfer.path))
                    assertEquals(File(received, "photo.jpg"), file)
                    assertArrayEquals(bytes, file.readBytes())
                    return
                }
            }
        }
    }

    @Test
    fun historyIsStoredEncrypted(): Unit = runBlocking {
        // The same key as the app, but other files.
        val separate = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = folder
            override fun getDatabasePath(name: String) = File(folder, name)
            override fun deleteDatabase(name: String) = File(folder, name).delete()
            override fun getApplicationContext(): Context = this
        }
        val box = KeystoreBox(separate)
        val database = Database(separate, box)
        val clips = ClipHistory(database)
        repeat(105) { clips.add("Desk", "secret text $it", "") }
        clips.add("", "secret text 50", "")
        val kept = withTimeout(20_000) {
            clips.clips.first { all -> all.firstOrNull()?.source?.isEmpty() == true }
        }
        assertEquals("the same text is kept once", 100, kept.size)
        assertEquals("secret text 50", kept.first().text)

        val log = ActivityLog(database, DeviceStore(separate, box))
        log.add(ActivityKind.FILE_SENT, "unknown", bytes = 5)
        val entry = withTimeout(20_000) { log.recent.first { it.isNotEmpty() } }.single()
        assertEquals(ActivityKind.FILE_SENT to 5L, entry.kind to entry.bytes)
        assertTrue(log.exportCsv().contains(",file_sent,,5,0\r\n"))

        val raw = folder.walk().filter { it.isFile }.joinToString("") { it.readText(Charsets.ISO_8859_1) }
        assertTrue(raw.length > 4096)
        assertFalse("SQLite format 3" in raw || "secret text" in raw)
        database.get().close()
    }

    @Test
    fun otherDevicesOnlySeeSharedFolders() {
        val shared = SharedFiles(app, Settings(app))
        val top = shared.list("", 0u, 100u).entries
        val root = top.single { it.id == "path:${receiveFolder.path}" }
        received.mkdirs()
        File(received, "b.txt").writeText("hello")
        File(received, "A.txt").writeText("hi")
        val page = shared.list("${root.id}/${received.name}", 0u, 1u)
        assertEquals("A.txt" to true, page.entries.single().name to page.hasMore)

        val inside = page.entries.single().id
        for (id in listOf(
            "path:/data/data/${app.packageName}", "path:${app.filesDir}", "path:/", "path:",
            "path:${receiveFolder.path}/../../DCIM", "path:${receiveFolder.path}-other/x",
            "doc:content://com.android.externalstorage.documents/tree/primary%3A|primary:",
        )) {
            assertThrows(id, FileProviderException.NotAllowed::class.java) { shared.list(id, 0u, 10u) }
            assertThrows(id, FileProviderException.NotAllowed::class.java) { shared.open(id) }
        }
        assertThrows(FileProviderException.NotFound::class.java) { shared.open("images/x") }
        if (!Settings(app).values.value.allowDeleting) {
            assertThrows(FileProviderException.NotAllowed::class.java) { shared.delete(inside) }
        }
    }
}
