package app.macndroid.service

import app.macndroid.core.Computer

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import app.macndroid.MacNDroidApp
import app.macndroid.R
import app.macndroid.core.Link
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class TransferItem(
    val id: String,
    val name: String,
    val size: Long,
    val outgoing: Boolean,
    val bytes: Long = 0,
    val state: State = State.Active,
    val uri: Uri? = null,
    val mime: String = "",
    val time: Long = System.currentTimeMillis(),
    /** Why it failed, when there's something useful to say ("Not enough space on this phone"). */
    val note: String? = null,
    /** Paused with the Pause button (here or on the computer), not by a dropped connection. */
    val byUser: Boolean = false,
) {
    /** `Paused`: the connection dropped (it continues where it stopped when the computer is back), or someone
     *  paused it ([byUser]). `Stopped`: someone stopped it. */
    enum class State { Active, Paused, Done, Failed, Stopped }
    val isFolder: Boolean get() = mime == FOLDER_MIME
    val progress: Float get() = if (size > 0) (bytes.toFloat() / size).coerceIn(0f, 1f) else if (state == State.Done) 1f else 0f
}

const val FOLDER_MIME = DocumentsContract.Document.MIME_TYPE_DIR

/** Global list the UI observes. */
object Transfers {
    private val _items = MutableStateFlow<List<TransferItem>>(emptyList())
    val items: StateFlow<List<TransferItem>> = _items

    fun add(t: TransferItem) { _items.value = (listOf(t) + _items.value).take(30) }
    fun update(id: String, f: (TransferItem) -> TransferItem) {
        _items.value = _items.value.map { if (it.id == id) f(it) else it }
    }
    fun clearFinished() {
        _items.value = _items.value.filter { it.state == TransferItem.State.Active || it.state == TransferItem.State.Paused }
    }
    fun clearAll() { _items.value = emptyList() }
}

/**
 * Phone ⇄ Mac file transfer. Received files go to Downloads/Mac n Droid.
 * A folder travels as one zip marked `folder: true` and is unpacked into a folder on arrival.
 */
class FileTransfers(private val ctx: Context) {
    private class Incoming(
        val uri: Uri?, val out: OutputStream, var name: String, val size: Long,
        val clipFile: File? = null, var written: Long = 0,
        val folderZip: File? = null,
    )

    /** What's needed to send a file again after the connection dropped (same id: the computer continues it). */
    private class Outgoing(
        val uri: Uri, val name: String, val size: Long, val mime: String, val folder: Boolean, val label: String,
        /** A temporary zip of a folder: deleted once it's through. */
        val zip: File?,
        /** Paused with the Pause button: waits for Resume, not for the computer to reconnect. */
        val byUser: Boolean = false,
    )

    companion object {
        /** Receives cut off by a dropped connection: the part already here (PROTOCOL.md, files2). */
        private val pausedIn = HashMap<String, Incoming>()
        /** Sends cut off by a dropped connection, sent again when the computer is back. */
        private val pausedOut = HashMap<String, Outgoing>()
        /** Room kept free beyond the file itself, so a transfer never fills the phone. */
        private const val SPACE_MARGIN = 200L * 1024 * 1024

        /** Unpaired, or a different computer: drop unfinished transfers and their parts. */
        fun forgetPaused(ctx: Context) {
            synchronized(pausedIn) {
                pausedIn.values.forEach { f ->
                    f.folderZip?.delete()
                    f.uri?.let { runCatching { ctx.contentResolver.delete(it, null, null) } }
                }
                pausedIn.clear()
            }
            synchronized(pausedOut) {
                pausedOut.values.forEach { it.zip?.delete() }
                pausedOut.clear()
            }
        }
    }

    /** Answers to our own `file_start` with `ready`: the offset to continue from, or the refusal. */
    private val replies = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<JSONObject>>()

    /** `file_ready` / `file_refuse` from the computer (on the Link read thread). */
    fun onReply(msg: JSONObject) {
        replies.remove(msg.optString("id"))?.complete(msg)
    }

    private fun canContinue() = Link.FILES2 in Link.computerCaps

    private fun freeSpace(): Long = runCatching {
        android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    private fun humanSize(n: Long): String = android.text.format.Formatter.formatShortFileSize(ctx, n)

    /** Written on the Link read thread; Pause and Stop may take one out from the main thread. */
    private val incoming = java.util.concurrent.ConcurrentHashMap<String, Incoming>()
    /** Pause or Stop pressed for a send in progress, by id (checked between pieces). */
    private val sendStops = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val sendLock = Mutex()

    // MARK: Mac → phone

    fun handleIncoming(msg: JSONObject) {
        // The id ends up in a cache file name: letters, digits, "-" and "_" only.
        val id = msg.optString("id").filter { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }.take(80)
        if (id.isEmpty()) return
        when (msg.optString("t")) {
            "file_start" -> start(id, msg)
            "file_chunk" -> incoming[id]?.let { f ->
                val data = Base64.decode(msg.optString("data"), Base64.DEFAULT)
                // (Paused or stopped at this moment: the stream is closed, and this piece comes again.)
                if (runCatching { f.out.write(data) }.isFailure) return
                val before = f.written
                f.written += data.size
                // Throttle UI updates to ~every 1 MiB.
                if (f.clipFile == null && f.written / (1 shl 20) != before / (1 shl 20)) {
                    Transfers.update(id) { it.copy(bytes = f.written) }
                }
            }
            "file_end" -> finish(id)
        }
    }

    private fun start(id: String, msg: JSONObject) {
        val name = msg.optString("name", "file").substringAfterLast('/').ifBlank { "file" }
        val size = msg.optLong("size")
        val ask = msg.optBoolean("ready")
        val clip = msg.optBoolean("clip")
        // The same transfer again after the connection dropped: carry on from what's already here.
        val part = if (clip) null else synchronized(pausedIn) { pausedIn.remove(id) }
        if (part != null && part.size == size) {
            val out = runCatching {
                part.folderZip?.let { java.io.FileOutputStream(it, true).buffered(256 * 1024) }
                    ?: part.uri?.let { ctx.contentResolver.openOutputStream(it, "wa")?.buffered(256 * 1024) }
            }.getOrNull()
            if (out != null) {
                incoming[id] = Incoming(part.uri, out, part.name, size, written = part.written, folderZip = part.folderZip)
                if (ask) Link.post(JSONObject().put("t", "file_ready").put("id", id).put("offset", part.written))
                Transfers.update(id) { it.copy(state = TransferItem.State.Active, bytes = part.written) }
                return
            }
        }
        // Not enough room: say so instead of filling the phone.
        if (!clip && size > 0) {
            val free = freeSpace()
            if (size + SPACE_MARGIN > free) {
                if (ask) Link.post(JSONObject().put("t", "file_refuse").put("id", id).put("reason", "space").put("free", free))
                Transfers.add(TransferItem(id, name, size, outgoing = false, state = TransferItem.State.Failed,
                    note = "Not enough space on this phone (${humanSize(free)} free)"))
                app.macndroid.core.Haptics.play(app.macndroid.core.Haptics.Kind.Failure)
                return
            }
        }
        if (ask) Link.post(JSONObject().put("t", "file_ready").put("id", id).put("offset", 0))
        if (clip) {
            // Clipboard image from the Mac: keep it private in cache, not in Downloads.
            val file = java.io.File(ClipboardSync.clipDir(ctx), "mac-${System.currentTimeMillis()}.png")
            incoming[id] = Incoming(null, file.outputStream().buffered(256 * 1024), name, size, clipFile = file)
            return
        }
        if (msg.optBoolean("folder")) {
            val folder = name.removeSuffix(".zip").ifBlank { "Folder" }
            val file = File(ctx.cacheDir, "incoming-$id.zip")
            incoming[id] = Incoming(null, file.outputStream().buffered(256 * 1024), folder, size, folderZip = file)
            Transfers.add(TransferItem(id, folder, size, outgoing = false, mime = FOLDER_MIME))
            return
        }
        val mime = msg.optString("mime").ifBlank {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "")) ?: "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Mac n Droid")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        val out = resolver.openOutputStream(uri)?.buffered(256 * 1024) ?: return
        incoming[id] = Incoming(uri, out, name, size)
        Transfers.add(TransferItem(id, name, size, outgoing = false, uri = uri, mime = mime))
    }

    private fun finish(id: String) {
        val f = incoming.remove(id) ?: return
        runCatching { f.out.close() }
        if (f.clipFile != null) {
            ClipboardSync.receiveImage(ctx, f.clipFile)
            app.macndroid.core.Haptics.play(app.macndroid.core.Haptics.Kind.Tick)
            return
        }
        f.folderZip?.let { zip ->
            // Unpack off the connection's read thread; it can take a while for big folders.
            unpacking++
            Link.scope.launch {
                val folder = runCatching { unpackFolder(zip, f.name) }.getOrNull()
                zip.delete()
                Transfers.update(id) {
                    if (folder != null) it.copy(name = folder, bytes = f.written, state = TransferItem.State.Done)
                    else it.copy(state = TransferItem.State.Failed)
                }
                main.post {
                    unpacking--
                    if (folder != null) {
                        f.name = folder
                        synchronized(receivedBatch) { receivedBatch.add(f) }
                        main.removeCallbacks(receivedSummary)
                        main.postDelayed(receivedSummary, 900)
                    } else {
                        app.macndroid.core.Haptics.play(app.macndroid.core.Haptics.Kind.Failure)
                    }
                }
            }
            return
        }
        val uri = f.uri ?: return
        ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        Transfers.update(id) { it.copy(bytes = f.written, state = TransferItem.State.Done) }
        synchronized(receivedBatch) { receivedBatch.add(f) }
        // One sound, tap and notification for a batch, shortly after the last file.
        main.removeCallbacks(receivedSummary)
        main.postDelayed(receivedSummary, 900)
    }

    /** Folders still being unpacked; touched only on the main thread. */
    private var unpacking = 0

    /**
     * Unpacks a received folder into Downloads/Mac n Droid/<name>, file by file through MediaStore.
     * Returns the folder's final name (" 2" is added if the name is taken).
     */
    private fun unpackFolder(zip: File, name: String): String {
        val safe = name.replace('/', '-').trim().trimStart('.').ifBlank { "Folder" }
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Mac n Droid")
        var folder = safe
        var n = 2
        while (File(root, folder).exists()) folder = "$safe ${n++}"
        ZipFile(zip).use { z ->
            // Clean every path: no "..", no leading "/", no Mac-only extras.
            val entries = z.entries().toList().filter { !it.isDirectory }.mapNotNull { e ->
                val parts = e.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
                if (parts.isEmpty() || parts.first() == "__MACOSX" || parts.last() == ".DS_Store") null else e to parts
            }
            // Zips made from a folder hold that folder at the top; drop it so files aren't nested twice.
            val top = entries.firstOrNull()?.second?.first()
            val strip = top != null && entries.all { it.second.size > 1 && it.second.first() == top }
            val resolver = ctx.contentResolver
            for ((entry, all) in entries) {
                val parts = if (strip) all.drop(1) else all
                val file = parts.last()
                val dirs = parts.dropLast(1).joinToString("/") { it.replace(Regex("^\\.+"), "_") }
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.substringAfterLast('.', "").lowercase())
                    ?: "application/octet-stream"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH,
                        listOf(Environment.DIRECTORY_DOWNLOADS, "Mac n Droid", folder, dirs).filter { it.isNotEmpty() }.joinToString("/"))
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
                resolver.openOutputStream(uri)?.use { out -> z.getInputStream(entry).use { it.copyTo(out, 256 * 1024) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
        }
        return folder
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val receivedBatch = mutableListOf<Incoming>()
    private val receivedSummary: Runnable = object : Runnable {
        override fun run() {
            if (unpacking > 0 || runCatching { incoming.values.any { it.clipFile == null } }.getOrDefault(false)) { main.postDelayed(this, 900); return }
            val batch = synchronized(receivedBatch) { receivedBatch.toList().also { receivedBatch.clear() } }
            if (batch.isEmpty()) return
            app.macndroid.core.Haptics.play(app.macndroid.core.Haptics.Kind.Success)
            notifyReceived(batch)
        }
    }

    private val sendBatch = mutableListOf<Pair<String, Boolean>>()
    @Volatile private var sendsActive = 0

    fun abortIncoming() {
        // A computer that can continue transfers: keep what arrived so far; sends pause by themselves (one waiting
        // for the computer's answer is told the connection dropped).
        val resumable = canContinue()
        replies.keys.toList().forEach { id -> replies.remove(id)?.complete(JSONObject().put("t", "dropped")) }
        incoming.forEach { (id, f) ->
            runCatching { f.out.close() }
            if (resumable && f.clipFile == null && f.size > 0) {
                synchronized(pausedIn) { pausedIn[id] = f }
                Transfers.update(id) { it.copy(state = TransferItem.State.Paused, bytes = f.written) }
                return@forEach
            }
            f.clipFile?.delete()
            f.folderZip?.delete()
            f.uri?.let { runCatching { ctx.contentResolver.delete(it, null, null) } }
            Transfers.update(id) { it.copy(state = TransferItem.State.Failed) }
        }
        incoming.clear()
    }

    /** The computer is back: send what was cut off, with the same ids, so it continues where it stopped. */
    fun resume() {
        val list = synchronized(pausedOut) {
            pausedOut.filterValues { !it.byUser }.also { l -> l.keys.forEach { pausedOut.remove(it) } }
        }
        for ((id, o) in list) {
            Transfers.update(id) { it.copy(state = TransferItem.State.Active) }
            synchronized(sendBatch) { sendsActive++ }
            Link.scope.launch {
                sendLock.withLock { stream(o.uri, id, o.name, o.size, o.mime, clip = false, folder = o.folder, label = o.label, zip = o.zip) }
            }
        }
    }

    // MARK: Pause, resume, stop

    /**
     * `file_pause` / `file_resume` / `file_cancel` for a transfer, pressed here ([fromComputer] false: the computer
     * is told too) or on the computer. The sender stops sending and keeps the file to continue; the receiver keeps
     * what it has, or deletes it when stopped.
     */
    fun control(t: String, id: String, fromComputer: Boolean) {
        val item = Transfers.items.value.firstOrNull { it.id == id } ?: return
        if (!fromComputer) Link.post(JSONObject().put("t", t).put("id", id))
        when (t) {
            "file_pause" -> {
                if (item.state != TransferItem.State.Active) return
                if (item.outgoing) { sendStops[id] = t; return }
                val f = incoming.remove(id) ?: return
                runCatching { f.out.close() }
                synchronized(pausedIn) { pausedIn[id] = f }
                Transfers.update(id) { it.copy(state = TransferItem.State.Paused, bytes = f.written, byUser = true) }
            }
            "file_resume" -> {
                if (item.state != TransferItem.State.Paused) return
                if (!item.outgoing) {
                    // The computer sends it again from where it stopped (its file_start finds the part kept here).
                    Transfers.update(id) { it.copy(byUser = false) }
                    return
                }
                val o = synchronized(pausedOut) { pausedOut.remove(id) } ?: return
                Transfers.update(id) { it.copy(state = TransferItem.State.Active, byUser = false) }
                synchronized(sendBatch) { sendsActive++ }
                Link.scope.launch {
                    sendLock.withLock { stream(o.uri, id, o.name, o.size, o.mime, clip = false, folder = o.folder, label = o.label, zip = o.zip) }
                }
            }
            "file_cancel" -> {
                if (item.state != TransferItem.State.Active && item.state != TransferItem.State.Paused) return
                if (item.outgoing) {
                    if (item.state == TransferItem.State.Active) sendStops[id] = t
                    synchronized(pausedOut) { pausedOut.remove(id) }?.zip?.delete()
                } else {
                    val f = incoming.remove(id) ?: synchronized(pausedIn) { pausedIn.remove(id) }
                    if (f != null) {
                        runCatching { f.out.close() }
                        f.clipFile?.delete()
                        f.folderZip?.delete()
                        f.uri?.let { runCatching { ctx.contentResolver.delete(it, null, null) } }
                    }
                }
                Transfers.update(id) { it.copy(state = TransferItem.State.Stopped, byUser = false) }
            }
        }
    }

    private fun notifyReceived(batch: List<Incoming>) {
        val f = batch.last()
        val uri = f.uri
        // One file opens directly; a folder opens Downloads; several open the app's Files tab.
        val pi = if (batch.size == 1 && f.folderZip != null) {
            val downloads = Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(ctx, f.name.hashCode(), downloads, PendingIntent.FLAG_IMMUTABLE)
        } else if (batch.size == 1 && uri != null) {
            val mime = ctx.contentResolver.getType(uri) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(ctx, uri.hashCode(), view, PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getActivity(ctx, 0, Intent(ctx, app.macndroid.ui.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        }
        val mac = app.macndroid.core.Prefs.pairing.value?.macName ?: Computer.word
        val n = NotificationCompat.Builder(ctx, MacNDroidApp.CH_FILES)
            .setSilent(!app.macndroid.core.Prefs.sounds.value)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setContentTitle(if (batch.size == 1) "Received from $mac" else "${batch.size} items from $mac")
            .setContentText(if (batch.size == 1) f.name else batch.joinToString(", ") { it.name })
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching {
            ctx.getSystemService(android.app.NotificationManager::class.java).notify((uri ?: f.name).hashCode(), n)
        }
    }

    // MARK: phone → Mac

    /** `clip` = clipboard image: it lands on the Mac's clipboard instead of in Downloads. */
    fun send(uris: List<Uri>, clip: Boolean = false) {
        for (uri in uris) {
            val (name, size) = meta(uri)
            val id = UUID.randomUUID().toString()
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            if (!clip) {
                Transfers.add(TransferItem(id, name, size, outgoing = true, uri = uri, mime = mime))
                synchronized(sendBatch) { sendsActive++ }
            }
            Link.scope.launch {
                sendLock.withLock { stream(uri, id, name, size, mime, clip) }
            }
        }
    }

    /** A photo or video the computer asked for from its Photos page (`gallery_get`). Opening it there ("view")
     *  goes quietly to its cache; "save" goes to its Downloads like any sent file. */
    fun sendGallery(uri: Uri, galleryId: String, view: Boolean) {
        val (name, size) = meta(uri)
        val id = UUID.randomUUID().toString()
        val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
        if (!view) {
            Transfers.add(TransferItem(id, name, size, outgoing = true, uri = uri, mime = mime))
            synchronized(sendBatch) { sendsActive++ }
        }
        Link.scope.launch {
            sendLock.withLock { stream(uri, id, name, size, mime, clip = false, gallery = galleryId, galleryView = view) }
        }
    }

    /** Sends a folder (from the system folder picker) as one zip, unpacked again on the Mac. */
    fun sendFolder(tree: Uri) {
        val id = UUID.randomUUID().toString()
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val name = displayName(DocumentsContract.buildDocumentUriUsingTree(tree, docId))
            ?.replace('/', '-')?.ifBlank { null } ?: "Folder"
        Transfers.add(TransferItem(id, name, 0, outgoing = true, mime = FOLDER_MIME))
        synchronized(sendBatch) { sendsActive++ }
        Link.scope.launch {
            val zip = File(ctx.cacheDir, "outgoing-$id.zip")
            try {
                val zipped = runCatching { zipTree(tree, docId, name, zip) }.isSuccess
                if (!zipped) {
                    Transfers.update(id) { it.copy(state = TransferItem.State.Failed) }
                    finishSend(name, false)
                    return@launch
                }
                val size = zip.length()
                Transfers.update(id) { it.copy(size = size) }
                sendLock.withLock { stream(Uri.fromFile(zip), id, "$name.zip", size, "application/zip", clip = false, folder = true, label = name, zip = zip) }
            } catch (e: Exception) {
                zip.delete()
                throw e
            }
        }
    }

    /** Zips the picked folder (with the folder itself at the top) into [out]. */
    private fun zipTree(tree: Uri, rootId: String, rootName: String, out: File) {
        val resolver = ctx.contentResolver
        ZipOutputStream(out.outputStream().buffered(256 * 1024)).use { zip ->
            zip.setLevel(1)   // Photos and videos don't shrink; keep it fast.
            fun walk(docId: String, path: String) {
                val children = mutableListOf<Triple<String, String, String>>()
                resolver.query(
                    DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId),
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null,
                )?.use { c -> while (c.moveToNext()) children += Triple(c.getString(0), c.getString(1) ?: "file", c.getString(2) ?: "") }
                if (children.isEmpty()) { zip.putNextEntry(ZipEntry(path)); zip.closeEntry(); return }
                for ((id, rawName, mime) in children) {
                    val name = rawName.replace('/', '-')
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) { walk(id, "$path$name/"); continue }
                    zip.putNextEntry(ZipEntry("$path$name"))
                    resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { it.copyTo(zip, 256 * 1024) }
                    zip.closeEntry()
                }
            }
            walk(rootId, "$rootName/")
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /**
     * `zip`: a temporary folder zip, deleted once it's through (kept while paused). With a computer that can continue
     * transfers (files2) it first asks whether there's room and where to continue, and a send cut off by a dropped
     * connection pauses and finishes when the computer is back.
     */
    private suspend fun stream(
        uri: Uri, id: String, name: String, size: Long, mime: String, clip: Boolean,
        folder: Boolean = false, label: String = name, gallery: String? = null, galleryView: Boolean = false,
        zip: File? = null,
    ) {
        val start = JSONObject().put("t", "file_start").put("id", id).put("name", name).put("size", size).put("mime", mime)
        if (clip) start.put("clip", true)
        if (folder) start.put("folder", true)
        if (gallery != null) start.put("gallery", gallery).put("view", galleryView)
        val ask = !clip && gallery == null && canContinue()
        val answer = if (ask) kotlinx.coroutines.CompletableDeferred<JSONObject>().also { replies[id] = it } else null
        if (ask) start.put("ready", true)
        var ok = Link.send(start)
        var dropped = !ok
        var refusedFree: Long? = null
        var stopped: String? = null
        var sent = 0L
        if (ok && answer != null) {
            val a = kotlinx.coroutines.withTimeoutOrNull(20_000) { answer.await() }
            replies.remove(id)
            when (a?.optString("t")) {
                "file_ready" -> sent = a.optLong("offset").coerceIn(0, size)
                "file_refuse" -> { ok = false; refusedFree = a.optLong("free") }
                "dropped" -> { ok = false; dropped = true }
                else -> ok = false
            }
        }
        if (ok) {
            try {
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    var skip = sent
                    while (skip > 0) { val n = input.skip(skip); if (n <= 0) break; skip -= n }
                    val buf = ByteArray(256 * 1024)
                    while (ok) {
                        sendStops.remove(id)?.let { stopped = it; ok = false }
                        if (!ok) break
                        val n = readFully(input, buf)
                        if (n <= 0) break
                        ok = Link.send(JSONObject().put("t", "file_chunk").put("id", id)
                            .put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)))
                        if (!ok) { dropped = true; break }
                        val before = sent
                        sent += n
                        if (sent / (1 shl 20) != before / (1 shl 20)) Transfers.update(id) { it.copy(bytes = sent) }
                    }
                } ?: run { ok = false }
            } catch (e: Exception) {
                ok = false
            }
        }
        if (ok) { ok = Link.send(JSONObject().put("t", "file_end").put("id", id)); dropped = !ok }
        sendStops.remove(id)
        val paused = (!ok && dropped && ask) || stopped == "file_pause"
        if (paused) {
            synchronized(pausedOut) { pausedOut[id] = Outgoing(uri, name, size, mime, folder, label, zip, byUser = stopped != null) }
        } else {
            zip?.delete()
        }
        val mac = app.macndroid.core.Prefs.pairing.value?.macName ?: Computer.word
        Transfers.update(id) {
            it.copy(bytes = sent, byUser = stopped == "file_pause",
                state = when {
                    ok -> TransferItem.State.Done
                    paused -> TransferItem.State.Paused
                    stopped != null -> TransferItem.State.Stopped
                    else -> TransferItem.State.Failed
                },
                note = refusedFree?.let { f -> "Not enough space on $mac (${humanSize(f)} free)" })
        }
        if (paused || stopped != null) { synchronized(sendBatch) { sendsActive-- }; return }
        if (galleryView) return
        if (clip) {
            app.macndroid.core.Haptics.play(if (ok) app.macndroid.core.Haptics.Kind.Tick else app.macndroid.core.Haptics.Kind.Failure)
            return
        }
        finishSend(label, ok)
    }

    /** One confirmation for the whole batch, after the last file. */
    private fun finishSend(name: String, ok: Boolean) {
        val batch = synchronized(sendBatch) {
            sendBatch.add(name to ok)
            sendsActive--
            if (sendsActive > 0) null else sendBatch.toList().also { sendBatch.clear() }
        } ?: return
        val failed = batch.count { !it.second }
        notifySent(batch.map { it.first }, failed)
        app.macndroid.core.Haptics.play(if (failed > 0) app.macndroid.core.Haptics.Kind.Failure else app.macndroid.core.Haptics.Kind.Success)
    }

    /** Short-lived confirmation with the channel's (subtle) sound. */
    private fun notifySent(names: List<String>, failed: Int) {
        val mac = app.macndroid.core.Prefs.pairing.value?.macName ?: Computer.word
        val ok = failed == 0
        val name = names.joinToString(", ")
        val n = NotificationCompat.Builder(ctx, MacNDroidApp.CH_SENT)
            .setSilent(!app.macndroid.core.Prefs.sounds.value)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setContentTitle(when {
                !ok && names.size > 1 -> "Couldn't send $failed of ${names.size} items to $mac"
                !ok -> "Couldn't send to $mac"
                names.size > 1 -> "Sent ${names.size} items to $mac"
                else -> "Sent to $mac"
            })
            .setContentText(name)
            .setTimeoutAfter(if (ok) 5_000 else 30_000)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching {
            ctx.getSystemService(android.app.NotificationManager::class.java).notify(("sent" + name).hashCode(), n)
        }
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun meta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = 0L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        return name to size
    }
}
