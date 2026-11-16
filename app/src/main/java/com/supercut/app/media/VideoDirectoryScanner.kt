package com.supercut.app.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Discovers sibling videos in the same directory as an opened video URI or within
 * an explicitly granted SAF directory tree.
 *
 * Defensive against Knox / Secure Folder / single-document SAF grants: any
 * [SecurityException] or unsupported provider query falls back cleanly to a
 * single-item [DirectoryPlaylist].
 */
interface DirectoryScanner {
    suspend fun scanSiblings(currentUri: Uri, treeUri: Uri? = null): DirectoryPlaylist
    suspend fun scanDirectoryTree(treeUri: Uri): DirectoryPlaylist
}

class VideoDirectoryScanner(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher
) : DirectoryScanner {

    override suspend fun scanSiblings(currentUri: Uri, treeUri: Uri?): DirectoryPlaylist =
        withContext(ioDispatcher) {
            val currentName = resolveDisplayName(context.contentResolver, currentUri)

            // 1. If user granted a directory tree covering this folder, query via DocumentsContract.
            if (treeUri != null) {
                val treeEntries = queryTreeVideos(context.contentResolver, treeUri)
                if (treeEntries.isNotEmpty()) {
                    val sorted = treeEntries.sortedWith(DirectoryPlaylist.naturalNameComparator)
                    val idx = findMatchingIndex(sorted, currentUri, currentName)
                    if (idx >= 0) {
                        return@withContext DirectoryPlaylist(entries = sorted, currentIndex = idx)
                    }
                }
            }

            // 2. file:// URIs (direct filesystem or test files)
            if (currentUri.scheme.equals("file", ignoreCase = true)) {
                val fileEntries = queryFileSiblings(currentUri)
                if (fileEntries.isNotEmpty()) {
                    val sorted = fileEntries.sortedWith(DirectoryPlaylist.naturalNameComparator)
                    val idx = sorted.indexOfFirst { it.uriString == currentUri.toString() }
                        .takeIf { it >= 0 } ?: 0
                    return@withContext DirectoryPlaylist(entries = sorted, currentIndex = idx)
                }
            }

            // 3. MediaStore or MediaDocumentsProvider URIs -> query same BUCKET_ID
            val mediaEntries = queryMediaStoreSiblings(context.contentResolver, currentUri)
            if (mediaEntries.isNotEmpty()) {
                val sorted = mediaEntries.sortedWith(DirectoryPlaylist.naturalNameComparator)
                val idx = findMatchingIndex(sorted, currentUri, currentName)
                if (idx >= 0) {
                    return@withContext DirectoryPlaylist(entries = sorted, currentIndex = idx)
                }
            }

            // 4. Fallback: single-item playlist (no sibling access granted)
            DirectoryPlaylist.single(currentUri.toString(), currentName)
        }

    override suspend fun scanDirectoryTree(treeUri: Uri): DirectoryPlaylist =
        withContext(ioDispatcher) {
            val entries = queryTreeVideos(context.contentResolver, treeUri)
                .sortedWith(DirectoryPlaylist.naturalNameComparator)
            if (entries.isEmpty()) {
                DirectoryPlaylist()
            } else {
                DirectoryPlaylist(entries = entries, currentIndex = 0)
            }
        }

    private fun queryTreeVideos(
        resolver: ContentResolver,
        treeUri: Uri
    ): List<DirectoryVideoEntry> {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            val results = mutableListOf<DirectoryVideoEntry>()
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val childId = if (idCol >= 0) cursor.getString(idCol) else continue
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    val name = (if (nameCol >= 0) cursor.getString(nameCol) else null) ?: childId
                    if (isVideoMimeOrExtension(mime, name)) {
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                        val modMs = if (modCol >= 0) cursor.getLong(modCol).coerceAtLeast(0L) else 0L
                        results.add(
                            DirectoryVideoEntry(
                                uriString = childUri.toString(),
                                displayName = name,
                                sizeBytes = size,
                                dateModifiedSec = modMs / 1000L
                            )
                        )
                    }
                }
            }
            results
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: UnsupportedOperationException) {
            emptyList()
        }
    }

    private fun queryFileSiblings(currentUri: Uri): List<DirectoryVideoEntry> {
        val path = currentUri.path ?: return emptyList()
        val currentFile = File(path)
        val parent = currentFile.parentFile ?: return emptyList()
        val files = try {
            parent.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return emptyList()

        return files
            .filter { it.isFile && isVideoExtension(it.name) }
            .map { file ->
                DirectoryVideoEntry(
                    uriString = Uri.fromFile(file).toString(),
                    displayName = file.name,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    dateModifiedSec = (file.lastModified() / 1000L).coerceAtLeast(0L)
                )
            }
    }

    private fun queryMediaStoreSiblings(
        resolver: ContentResolver,
        currentUri: Uri
    ): List<DirectoryVideoEntry> {
        val mediaId = extractMediaStoreId(currentUri)
        val bucketId = resolveBucketId(resolver, currentUri, mediaId) ?: return emptyList()

        return try {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.MIME_TYPE
            )
            val selection = "${MediaStore.Video.Media.BUCKET_ID} = ?"
            val args = arrayOf(bucketId)
            val results = mutableListOf<DirectoryVideoEntry>()

            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                "${MediaStore.Video.Media.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                val modCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = if (idCol >= 0) cursor.getLong(idCol) else continue
                    val name = (if (nameCol >= 0) cursor.getString(nameCol) else null) ?: "video_$id"
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    if (isVideoMimeOrExtension(mime, name)) {
                        val itemUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                        val modSec = if (modCol >= 0) cursor.getLong(modCol).coerceAtLeast(0L) else 0L
                        results.add(
                            DirectoryVideoEntry(
                                uriString = itemUri.toString(),
                                displayName = name,
                                sizeBytes = size,
                                dateModifiedSec = modSec
                            )
                        )
                    }
                }
            }
            results
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun resolveBucketId(
        resolver: ContentResolver,
        currentUri: Uri,
        mediaId: Long?
    ): String? {
        return try {
            val queryUri = if (mediaId != null) {
                ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, mediaId)
            } else {
                currentUri
            }
            resolver.query(
                queryUri,
                arrayOf(MediaStore.Video.Media.BUCKET_ID),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_ID)
                    if (col >= 0) cursor.getString(col) else null
                } else {
                    null
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }
    }

    private fun extractMediaStoreId(uri: Uri): Long? {
        if (uri.authority == "com.android.providers.media.documents") {
            val docId = try {
                DocumentsContract.getDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
            val parts = docId.split(":")
            if (parts.size == 2 && parts[0] == "video") {
                return parts[1].toLongOrNull()
            }
        }
        if (uri.authority == MediaStore.AUTHORITY) {
            return uri.lastPathSegment?.toLongOrNull()
        }
        return null
    }

    private fun findMatchingIndex(
        entries: List<DirectoryVideoEntry>,
        currentUri: Uri,
        currentName: String
    ): Int {
        val exactIdx = entries.indexOfFirst { it.uriString == currentUri.toString() }
        if (exactIdx >= 0) return exactIdx

        val mediaId = extractMediaStoreId(currentUri)
        if (mediaId != null) {
            val expectedMediaUri = ContentUris.withAppendedId(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                mediaId
            ).toString()
            val mediaIdx = entries.indexOfFirst { it.uriString == expectedMediaUri }
            if (mediaIdx >= 0) return mediaIdx
        }

        return entries.indexOfFirst { it.displayName == currentName }
    }

    private fun resolveDisplayName(resolver: ContentResolver, uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.lastPathSegment ?: "video.mp4"
        }
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (col >= 0) cursor.getString(col) else null
                } else {
                    null
                }
            } ?: uri.lastPathSegment ?: "video.mp4"
        } catch (_: SecurityException) {
            uri.lastPathSegment ?: "video.mp4"
        } catch (_: IllegalArgumentException) {
            uri.lastPathSegment ?: "video.mp4"
        }
    }

    companion object {
        private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "mkv", "webm", "3gp", "m4v", "avi")

        internal fun isVideoExtension(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in VIDEO_EXTENSIONS
        }

        internal fun isVideoMimeOrExtension(mimeType: String?, name: String): Boolean {
            if (mimeType != null && mimeType.startsWith("video/", ignoreCase = true)) return true
            return isVideoExtension(name)
        }
    }
}
