package com.supercut.app.export

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import com.supercut.app.media.SafeFileName
import com.supercut.app.media.VideoUris
import java.io.File

sealed interface WriteAccess {
    /** [uri] can be opened for writing right now. */
    data class Writable(val uri: Uri) : WriteAccess

    /** The system has to ask the user first; launch [intentSender], then write to [uri]. */
    data class NeedsConsent(val intentSender: IntentSender, val uri: Uri) : WriteAccess
    data object Denied : WriteAccess
}

sealed interface DeleteAccess {
    data object Deleted : DeleteAccess

    /**
     * The system has to ask the user first; launch [intentSender]. When [deletesOnApproval]
     * is true (Android 11+) approval deletes the file; otherwise call
     * [ExportDestinationResolver.deleteAfterConsent] with [uri] afterwards.
     */
    data class NeedsConsent(
        val intentSender: IntentSender,
        val uri: Uri,
        val deletesOnApproval: Boolean
    ) : DeleteAccess
    data object Denied : DeleteAccess
}

/**
 * Works out where an export can be written under scoped storage:
 * overwriting the opened file, or creating a new file in the same folder.
 */
class ExportDestinationResolver(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher
) {
    private val resolver get() = context.contentResolver

    /** Checks (without truncating anything) whether the source file can be overwritten. */
    suspend fun resolveWritable(source: Uri): WriteAccess = withContext(ioDispatcher) {
        if (VideoUris.isFile(source)) {
            val file = source.path?.let { File(it) }
            return@withContext if (file != null && file.canWrite() && !VideoUris.isInsideAppStorage(context, file)) {
                WriteAccess.Writable(source)
            } else {
                WriteAccess.Denied
            }
        }

        try {
            if (canOpenReadWrite(source)) return@withContext WriteAccess.Writable(source)
            WriteAccess.Denied
        } catch (first: SecurityException) {
            val mediaUri = VideoUris.mediaStoreUriFor(source) ?: return@withContext WriteAccess.Denied
            var denial: SecurityException = first
            if (mediaUri != source) {
                try {
                    if (canOpenReadWrite(mediaUri)) return@withContext WriteAccess.Writable(mediaUri)
                } catch (second: SecurityException) {
                    denial = second
                } catch (_: Exception) {
                    return@withContext WriteAccess.Denied
                }
            }
            consentRequestFor(mediaUri, denial)
        } catch (_: Exception) {
            WriteAccess.Denied
        }
    }

    /**
     * Creates an empty [displayName] next to [source]. Returns null when the folder
     * can't be written to without the user picking a location.
     */
    suspend fun createSibling(source: Uri, treeUri: Uri?, displayName: String): Uri? =
        withContext(ioDispatcher) {
            val safeName = SafeFileName.sanitize(displayName)
            try {
                createInTree(source, treeUri, safeName)
                    ?: createNextToFile(source, safeName)
                    ?: createInMediaStore(source, safeName)
            } catch (_: Exception) {
                null
            }
        }

    /** Publishes a MediaStore item that was created as pending. No-op for other URIs. */
    suspend fun publish(uri: Uri) = withContext(ioDispatcher) {
        if (uri.authority != MediaStore.AUTHORITY) return@withContext
        try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, values, null, null)
        } catch (_: Exception) {
        }
    }

    /** Removes a destination this export created, after a failed or cancelled export. */
    suspend fun deleteQuietly(uri: Uri) = withContext(ioDispatcher) {
        try {
            when {
                VideoUris.isFile(uri) -> uri.path?.let { File(it).delete() }
                DocumentsContract.isDocumentUri(context, uri) ->
                    DocumentsContract.deleteDocument(resolver, uri)
                else -> resolver.delete(uri, null, null)
            }
        } catch (_: Exception) {
        }
        Unit
    }

    /**
     * Deletes the original video [source] (only ever called after its edit was saved as a
     * separate file, and after the user confirmed). Tries, in order: the plain file, the
     * documents provider that handed it out (Files app / granted folder), then MediaStore,
     * which may need the user's consent.
     */
    suspend fun deleteSource(source: Uri): DeleteAccess = withContext(ioDispatcher) {
        if (VideoUris.isFile(source)) {
            val file = source.path?.let { File(it) }
            return@withContext if (
                file != null && file.isFile && !VideoUris.isInsideAppStorage(context, file) && file.delete()
            ) {
                DeleteAccess.Deleted
            } else {
                DeleteAccess.Denied
            }
        }
        if (!VideoUris.isContent(source)) return@withContext DeleteAccess.Denied

        if (DocumentsContract.isDocumentUri(context, source)) {
            try {
                if (DocumentsContract.deleteDocument(resolver, source)) {
                    return@withContext DeleteAccess.Deleted
                }
            } catch (_: Exception) {
                // No delete grant or not supported by this provider: try MediaStore below.
            }
        }

        val mediaUri = VideoUris.mediaStoreUriFor(source)
            ?: findMediaStoreVideo(source)
            ?: return@withContext DeleteAccess.Denied
        try {
            if (resolver.delete(mediaUri, null, null) > 0) return@withContext DeleteAccess.Deleted
            deleteConsentFor(mediaUri, denial = null)
        } catch (denial: SecurityException) {
            deleteConsentFor(mediaUri, denial)
        } catch (_: Exception) {
            DeleteAccess.Denied
        }
    }

    /** Android 10: after the user approved, the delete itself still has to be done. */
    suspend fun deleteAfterConsent(mediaUri: Uri): Boolean = withContext(ioDispatcher) {
        try {
            resolver.delete(mediaUri, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    private fun deleteConsentFor(mediaUri: Uri, denial: SecurityException?): DeleteAccess {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val request = MediaStore.createDeleteRequest(resolver, listOf(mediaUri))
                DeleteAccess.NeedsConsent(request.intentSender, mediaUri, deletesOnApproval = true)
            } else if (denial is RecoverableSecurityException) {
                DeleteAccess.NeedsConsent(
                    denial.userAction.actionIntent.intentSender,
                    mediaUri,
                    deletesOnApproval = false
                )
            } else {
                DeleteAccess.Denied
            }
        } catch (_: Exception) {
            DeleteAccess.Denied
        }
    }

    /** MediaStore row for a Files-app document ("primary:<folder>/<name>"), if it is indexed. */
    private fun findMediaStoreVideo(source: Uri): Uri? {
        if (source.authority != VideoUris.EXTERNAL_STORAGE_AUTHORITY) return null
        return try {
            val docId = DocumentsContract.getDocumentId(source)
            if (!docId.startsWith("primary:")) return null
            val path = docId.removePrefix("primary:")
            val folder = path.substringBeforeLast('/', "")
            val name = path.substringAfterLast('/')
            if (folder.isEmpty() || name.isEmpty()) return null
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf("$folder/", name),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun canOpenReadWrite(uri: Uri): Boolean {
        val descriptor = resolver.openFileDescriptor(uri, "rw") ?: return false
        descriptor.close()
        return true
    }

    private fun consentRequestFor(mediaUri: Uri, denial: SecurityException): WriteAccess {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val request = MediaStore.createWriteRequest(resolver, listOf(mediaUri))
                WriteAccess.NeedsConsent(request.intentSender, mediaUri)
            } else if (denial is RecoverableSecurityException) {
                WriteAccess.NeedsConsent(denial.userAction.actionIntent.intentSender, mediaUri)
            } else {
                WriteAccess.Denied
            }
        } catch (_: Exception) {
            WriteAccess.Denied
        }
    }

    private fun createInTree(source: Uri, treeUri: Uri?, displayName: String): Uri? {
        if (treeUri == null || source.authority != treeUri.authority) return null
        val segments = source.pathSegments
        val isTreeDocument = segments.size >= 4 && segments[0] == "tree" && segments[2] == "document"
        if (!isTreeDocument) return null

        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        if (DocumentsContract.getTreeDocumentId(source) != treeDocId) return null

        // The scanner only lists direct children of the granted folder, so that folder is the parent.
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        return DocumentsContract.createDocument(resolver, parent, MP4_MIME, displayName)
    }

    private fun createNextToFile(source: Uri, displayName: String): Uri? {
        if (!VideoUris.isFile(source)) return null
        val parent = source.path?.let { File(it).canonicalFile.parentFile } ?: return null
        if (VideoUris.isInsideAppStorage(context, parent)) return null
        val base = displayName.substringBeforeLast('.')
        val ext = displayName.substringAfterLast('.', "mp4")
        var candidate = File(parent, displayName)
        var counter = 1
        while (candidate.exists()) {
            candidate = File(parent, "$base ($counter).$ext")
            counter++
        }
        // Belt and braces: the new file must sit directly in the source's folder.
        if (candidate.canonicalFile.parentFile != parent) return null
        return if (candidate.createNewFile()) Uri.fromFile(candidate) else null
    }

    private fun createInMediaStore(source: Uri, displayName: String): Uri? {
        val location = mediaLocationOf(source) ?: return null
        val relativePath = location.relativePath.trimStart('/')
        val collection = when (relativePath.substringBefore('/')) {
            "DCIM", "Movies", "Pictures" -> MediaStore.Video.Media.getContentUri(location.volume)
            "Download" -> MediaStore.Downloads.getContentUri(location.volume)
            else -> return null
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, MP4_MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(collection, values)
    }

    private data class MediaLocation(val volume: String, val relativePath: String)

    private fun mediaLocationOf(source: Uri): MediaLocation? {
        val mediaUri = VideoUris.mediaStoreUriFor(source)
        if (mediaUri != null) {
            val projection = arrayOf(
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME
            )
            resolver.query(mediaUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val path = cursor.getString(0)
                    val volume = cursor.getString(1) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                    if (!path.isNullOrBlank()) return MediaLocation(volume, path)
                }
            }
            return null
        }

        // Files app / "Internal storage" documents: the document id is "primary:<relative path>".
        if (source.authority == VideoUris.EXTERNAL_STORAGE_AUTHORITY) {
            val docId = DocumentsContract.getDocumentId(source)
            if (!docId.startsWith("primary:")) return null
            val folder = docId.removePrefix("primary:").substringBeforeLast('/', "")
            if (folder.isEmpty()) return null
            return MediaLocation(MediaStore.VOLUME_EXTERNAL_PRIMARY, "$folder/")
        }
        return null
    }

    private companion object {
        const val MP4_MIME = "video/mp4"
    }
}
