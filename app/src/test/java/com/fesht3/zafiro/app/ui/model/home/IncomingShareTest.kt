package com.fesht3.zafiro.app.ui.model.home

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.fesht3.zafiro.app.share.IncomingShare
import com.fesht3.zafiro.app.share.SharedFileInbox
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncomingShareTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.setupContentProvider(FakeShareProvider::class.java, AUTHORITY)
    }

    @Test
    fun parsesTextOnlySendWithoutStream() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://example.com and caption")
        }

        val share = IncomingShare.parse(context, intent)

        assertNotNull(share)
        assertEquals(emptyList<String>(), share!!.imageUris)
        assertEquals(emptyList<String>(), share.fileUris)
        assertEquals("https://example.com and caption", share.text)
    }

    @Test
    fun parsesSingleImageDeduplicatesClipDataAndKeepsCaption() {
        val photo = contentUri("photo")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, photo)
            clipData = ClipData.newRawUri("photo", photo)
            putExtra(Intent.EXTRA_TEXT, "caption")
        }

        val share = IncomingShare.parse(context, intent)!!

        assertEquals(listOf(photo.toString()), share.imageUris)
        assertTrue(share.fileUris.isEmpty())
        assertEquals("caption", share.text)
    }

    @Test
    fun parsesMultipleStreamsByResolvedMimePreservingOrderAndDeduplicating() {
        val photo = contentUri("photo")
        val doc = contentUri("doc")
        val blob = contentUri("blob")
        val unknown = contentUri("unknown")
        val textFile = contentUri("textfile")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(photo, doc, blob, unknown))
            clipData = ClipData.newRawUri("duplicate photo", photo).apply {
                addItem(ClipData.Item(textFile))
            }
        }

        val share = IncomingShare.parse(context, intent)!!

        assertEquals(listOf(photo.toString()), share.imageUris)
        assertEquals(listOf(doc.toString(), blob.toString(), unknown.toString(), textFile.toString()), share.fileUris)
        assertNull(share.text)
    }

    @Test
    fun fallsBackToIntentImageTypeOnlyWhenResolverHasNoSpecificType() {
        val unknown = contentUri("unknown")
        val blob = contentUri("blob")
        val doc = contentUri("doc")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/png"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(unknown, blob, doc))
        }

        val share = IncomingShare.parse(context, intent)!!

        assertEquals(listOf(unknown.toString(), blob.toString()), share.imageUris)
        assertEquals(listOf(doc.toString()), share.fileUris)
    }

    @Test
    fun returnsNullForUnsupportedActionOrNothingShareable() {
        val view = Intent(Intent.ACTION_VIEW, contentUri("photo"))
        val emptySend = Intent(Intent.ACTION_SEND).apply { type = "text/plain" }
        val blankText = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "   ")
        }

        assertNull(IncomingShare.parse(context, null))
        assertNull(IncomingShare.parse(context, view))
        assertNull(IncomingShare.parse(context, emptySend))
        assertNull(IncomingShare.parse(context, blankText))
    }

    @Test
    fun sharedFileInboxCopiesContentWithUniqueSanitizedNames() = runTest {
        val inboxDir = File(context.filesDir, "shared_inbox").apply { deleteRecursively() }

        val first = SharedFileInbox.import(context, contentUri("doc").toString())
        val second = SharedFileInbox.import(context, contentUri("doc").toString())

        assertEquals(inboxDir, first.parentFile)
        assertEquals("report (final).pdf", first.name)
        assertEquals("report (final) (1).pdf", second.name)
        assertEquals("hello shared file", first.readText())
        assertEquals("hello shared file", second.readText())
    }

    @Test
    fun sharedFileInboxThrowsAndLeavesNoPartialFileWhenUnreadable() = runTest {
        val inboxDir = File(context.filesDir, "shared_inbox").apply { deleteRecursively() }

        val result = runCatching { SharedFileInbox.import(context, contentUri("missing").toString()) }

        assertTrue(result.isFailure)
        assertTrue(inboxDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun sanitizeDisplayNameRemovesSeparatorsAndControlCharacters() {
        assertEquals(".._.._etc_passwd", SharedFileInbox.sanitizeDisplayName("../../etc/passwd"))
        assertEquals("shared_file", SharedFileInbox.sanitizeDisplayName(".."))
        assertEquals("shared_file", SharedFileInbox.sanitizeDisplayName("   "))
        assertEquals("shared_file", SharedFileInbox.sanitizeDisplayName(null))
        assertEquals("a_b_c.txt", SharedFileInbox.sanitizeDisplayName("a:b\nc.txt"))
        val truncated = SharedFileInbox.sanitizeDisplayName("x".repeat(500) + ".png")
        assertEquals(120, truncated.length)
        assertTrue(truncated.endsWith(".png"))
    }

    private fun contentUri(segment: String): Uri = Uri.parse("content://$AUTHORITY/$segment")

    class FakeShareProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = when (uri.lastPathSegment) {
            "photo" -> "image/jpeg"
            "doc" -> "application/pdf"
            "blob" -> "application/octet-stream"
            "textfile" -> "text/plain"
            else -> null
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            if (uri.lastPathSegment != "doc") return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf("report (final).pdf"))
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "missing") throw FileNotFoundException(uri.toString())
            val file = File.createTempFile("share-provider-", ".bin", context!!.cacheDir).apply {
                writeText("hello shared file")
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    companion object {
        private const val AUTHORITY = "com.fesht3.zafiro.test.share"
    }
}
