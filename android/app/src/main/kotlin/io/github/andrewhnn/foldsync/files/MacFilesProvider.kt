package io.github.andrewhnn.foldsync.files

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import io.github.andrewhnn.foldsync.R
import java.io.FileNotFoundException
import java.io.IOException

/** The Mac's home folder in Android's Files app and file pickers. Reads only. A document's id is its path, "/" the folder itself. */
class MacFilesProvider : DocumentsProvider() {
    private val reader by lazy { Handler(HandlerThread("mac-files").apply { start() }.looper) }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: ROOT)
        val mac = MacFiles.mac(context!!) ?: return cursor
        cursor.newRow()
            .add(Root.COLUMN_ROOT_ID, "mac")
            .add(Root.COLUMN_DOCUMENT_ID, TOP)
            .add(Root.COLUMN_TITLE, mac)
            .add(Root.COLUMN_ICON, R.drawable.ic_computer)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD)
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DOCUMENT)
        add(cursor, documentId, entry(documentId))
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = Children(projection ?: DOCUMENT)
        try {
            shared()
            val folder = path(parentDocumentId)
            val all = MacFiles.ask { link, left ->
                val found = mutableListOf<FilesWire.Entry>()
                var at = 0
                do {
                    val page = link.list(folder, at, left())
                    found += page.entries
                    at += page.sent
                } while (page.more && page.sent > 0)
                found
            }
            for (e in all) add(cursor, if (parentDocumentId == TOP) TOP + e.name else "$parentDocumentId/${e.name}", e)
        } catch (e: FilesWire.Refused) {
            if (!e.denied) throw FileNotFoundException("missing")
            cursor.problem = context!!.getString(R.string.mac_files_denied)
        } catch (e: FileNotFoundException) {
            throw e
        } catch (_: IOException) {
            cursor.problem = context!!.getString(R.string.mac_files_away)
        }
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        documentId != parentDocumentId && documentId.startsWith(if (parentDocumentId == TOP) TOP else "$parentDocumentId/")

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw UnsupportedOperationException("read only")
        val mac = MacFiles.source(context!!) ?: throw FileNotFoundException("not shared")
        val reading = Reading(context!!, mac, path(documentId))
        try {
            reading.open()
        } catch (e: IOException) {
            throw FileNotFoundException(e.message)
        }
        return context!!.getSystemService(StorageManager::class.java)
            .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, reading, reader)
    }

    /** One open file of one Mac. */
    private class Reading(private val context: Context, private val mac: String, private val path: String) : ProxyFileDescriptorCallback() {
        private lateinit var file: FilesWire.Entry
        private var chunk = ByteArray(0)
        private var start = 0L

        /** Reads the first part too, so that a file the Mac can't give yet fails before an app has it. One wait for both. */
        fun open() {
            chunk = ask { link, left ->
                file = link.stat(path, left())
                if (file.dir) ByteArray(0) else link.read(path, file, 0, left())
            }
            if (file.dir) throw FileNotFoundException("a folder")
        }

        override fun onGetSize() = file.size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            var done = 0
            while (done < size) {
                val at = offset + done
                if (at < start || at >= start + chunk.size) {
                    chunk = try {
                        ask { link, left -> link.read(path, file, at, left()) }
                    } catch (_: IOException) {
                        throw ErrnoException("read", OsConstants.EIO)
                    }
                    start = at
                    if (chunk.isEmpty()) break
                }
                val from = (at - start).toInt()
                val n = minOf(size - done, chunk.size - from)
                System.arraycopy(chunk, from, data, done, n)
                done += n
            }
            return done
        }

        override fun onRelease() { chunk = ByteArray(0) }

        /** Never the same path on another Mac. */
        private fun <T> ask(question: (FilesWire.Link, left: () -> Int) -> T): T = MacFiles.ask { link, left ->
            if (MacFiles.source(context) != mac) throw FilesWire.Refused("another Mac")
            question(link, left)
        }
    }

    /** A list that can say why it is empty. */
    private class Children(columns: Array<out String>) : MatrixCursor(columns) {
        var problem: String? = null
        override fun getExtras(): Bundle = Bundle().apply { problem?.let { putString(DocumentsContract.EXTRA_ERROR, it) } }
    }

    private fun shared() { if (MacFiles.mac(context!!) == null) throw FileNotFoundException("not shared") }

    private fun entry(id: String): FilesWire.Entry {
        shared()
        if (id == TOP) return FilesWire.Entry(MacFiles.mac(context!!) ?: "Mac", true, 0, 0)
        val path = path(id)
        return try {
            MacFiles.ask { link, left -> link.stat(path, left()) }
        } catch (e: IOException) {
            throw FileNotFoundException(e.message)
        }
    }

    private fun path(id: String): String = if (id.startsWith(TOP)) id.substring(1) else throw FileNotFoundException("bad id")

    private fun add(cursor: MatrixCursor, id: String, e: FilesWire.Entry) {
        val row = cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, e.name)
            .add(Document.COLUMN_MIME_TYPE, if (e.dir) Document.MIME_TYPE_DIR else type(e.name))
            .add(Document.COLUMN_FLAGS, 0)
        if (!e.dir) row.add(Document.COLUMN_SIZE, e.size)
        if (e.modified > 0) row.add(Document.COLUMN_LAST_MODIFIED, e.modified)
    }

    private fun type(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    private companion object {
        const val TOP = "/"
        val ROOT = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_ICON, Root.COLUMN_FLAGS)
        val DOCUMENT = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
