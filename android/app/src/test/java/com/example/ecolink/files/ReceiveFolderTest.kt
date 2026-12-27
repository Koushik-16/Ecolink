package com.example.ecolink.files

import android.app.Application
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import com.example.ecolink.Settings
import com.example.ecolink.link.receiveFolder
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A folder in another app, like the ones in Android's picker. Ids are paths. */
class FolderProvider : DocumentsProvider() {
    override fun onCreate() = true
    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(emptyArray())
    override fun isChildDocument(parent: String, document: String) = document.startsWith(parent)

    private fun rows(files: List<File>, columns: Array<String>?): Cursor =
        MatrixCursor(checkNotNull(columns)).apply {
            for (file in files) {
                newRow().add(Document.COLUMN_DOCUMENT_ID, file.path).add(Document.COLUMN_DISPLAY_NAME, file.name)
                    .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "a/b")
                    .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            }
        }

    override fun queryDocument(id: String, projection: Array<String>?): Cursor {
        if (!File(id).exists()) throw FileNotFoundException(id)
        return rows(listOf(File(id)), projection)
    }

    override fun queryChildDocuments(id: String, projection: Array<String>?, order: String?): Cursor =
        rows(File(id).listFiles().orEmpty().toList(), projection)

    override fun createDocument(parent: String, type: String, name: String): String {
        if (!File(parent).isDirectory) throw FileNotFoundException(parent)
        val file = generateSequence(0) { it + 1 }
            .map { File(parent, if (it == 0) name else "$name ($it)") }.first { !it.exists() }
        if (type == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()
        return file.path
    }

    override fun deleteDocument(id: String) {
        File(id).delete()
    }

    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (isFull) throw FileNotFoundException("No space")
        return ParcelFileDescriptor.open(File(id), ParcelFileDescriptor.parseMode(mode))
    }

    companion object {
        var isFull = false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ReceiveFolderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = Settings(context)
    private val folder = ReceiveFolder(context, settings)
    private val chosen = File(context.cacheDir, "Chosen").apply { mkdirs() }
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri("test.files", chosen.path)

    @Before
    fun setUp() {
        FolderProvider.isFull = false
        val info = ProviderInfo().apply {
            authority = "test.files"
            exported = true
            grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        }
        Robolectric.buildContentProvider(FolderProvider::class.java).create(info)
    }

    private fun received(path: String, text: String) = File(receiveFolder, path).apply {
        parentFile?.mkdirs()
        writeText(text)
    }

    private fun take(file: File) = runBlocking { folder.take(file) }

    @Test
    fun `without a choice files stay in Downloads`() {
        val file = received("a.txt", "hello")
        assertNull(folder.name())
        assertNull(take(file))
        assertTrue(file.exists())
    }

    @Test
    fun `files move to the chosen folder`() {
        folder.choose(tree)
        assertEquals("Chosen", folder.name())
        val file = received("a.txt", "hello")
        assertNotNull(take(file))
        assertEquals("hello", File(chosen, "a.txt").readText())
        assertFalse(file.exists())

        assertNotNull(take(received("a.txt", "another")))
        assertEquals("nothing is overwritten", "hello", File(chosen, "a.txt").readText())
    }

    @Test
    fun `sent folders keep their structure`() {
        folder.choose(tree)
        take(received("Trip/Day 1/a.jpg", "1"))
        take(received("Trip/Day 1/b.jpg", "2"))
        assertEquals("1", File(chosen, "Trip/Day 1/a.jpg").readText())
        assertEquals("2", File(chosen, "Trip/Day 1/b.jpg").readText())
        assertFalse("empty folders are removed", File(receiveFolder, "Trip").exists())
    }

    @Test
    fun `a file is not lost when the folder is gone or full`() {
        folder.choose(tree)
        FolderProvider.isFull = true
        val file = received("a.txt", "hello")
        assertNull(take(file))
        assertEquals("hello", file.readText())
        assertTrue("no empty copy stays behind", chosen.listFiles().orEmpty().isEmpty())

        FolderProvider.isFull = false
        chosen.deleteRecursively()
        assertNull(folder.name())
        assertNull(take(file))
        assertEquals("hello", file.readText())
    }

    @Test
    fun `other devices see the folder only if it was also added for them`() {
        val shared = SharedFiles(context, settings)
        folder.choose(tree)
        assertTrue(shared.addedFolders().isEmpty())
        shared.addFolder(tree)
        assertEquals(listOf("Chosen"), shared.addedFolders().map { it.second })
        folder.reset()
        assertEquals("still added", 1, shared.addedFolders().size)
        folder.choose(tree)
        shared.removeFolder(tree)
        assertTrue(shared.addedFolders().isEmpty())
        assertEquals("still chosen", "Chosen", folder.name())
    }
}
