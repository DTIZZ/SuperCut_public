package com.supercut.app.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/**
 * One place for working out what kind of location a video [Uri] points at
 * (plain file, MediaStore item, Media/Files-app document) and for the lookups that
 * the scanner, metadata reader and export destination resolver all need.
 */
object VideoUris {
    const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"
    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    fun isFile(uri: Uri): Boolean = uri.scheme.equals(ContentResolver.SCHEME_FILE, ignoreCase = true)

    fun isContent(uri: Uri): Boolean =
        uri.scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true)

    /** MediaStore row id for a `content://media/...` or Media-documents `video:<id>` URI. */
    fun mediaStoreId(uri: Uri): Long? = when (uri.authority) {
        MediaStore.AUTHORITY -> uri.lastPathSegment?.toLongOrNull()
        MEDIA_DOCUMENTS_AUTHORITY -> {
            val docId = try {
                DocumentsContract.getDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            }
            val parts = docId?.split(":")
            if (parts != null && parts.size == 2 && parts[0] == "video") parts[1].toLongOrNull() else null
        }
        else -> null
    }

    /** The MediaStore item URI behind [uri], or null when it is not a MediaStore video. */
    fun mediaStoreUriFor(uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) {
            return if (uri.lastPathSegment?.toLongOrNull() != null) uri else null
        }
        val id = mediaStoreId(uri) ?: return null
        return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    }

    /** A safe single-component display name for [uri] (see [SafeFileName]). */
    fun displayName(resolver: ContentResolver, uri: Uri): String {
        val raw = if (isFile(uri)) {
            uri.path?.let { File(it).name }
        } else {
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (col >= 0) cursor.getString(col) else null
                        } else {
                            null
                        }
                    }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } ?: uri.lastPathSegment
        }
        return SafeFileName.sanitize(raw ?: DEFAULT_NAME)
    }

    /**
     * Size in bytes of the file behind [uri], or null when it can't be found out.
     * The open file's own size comes first: after a file is overwritten in place, the
     * MediaStore / provider SIZE column can still hold the old size until it is rescanned.
     */
    fun sizeBytes(resolver: ContentResolver, uri: Uri): Long? {
        if (isFile(uri)) {
            return uri.path?.let { File(it) }?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }
        }
        val fromDescriptor = try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // SecurityException, IllegalArgumentException, IllegalStateException from providers.
            null
        }
        if (fromDescriptor != null && fromDescriptor > 0L) return fromDescriptor
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val col = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst() && col >= 0 && !cursor.isNull(col)) cursor.getLong(col) else null
            }?.takeIf { it > 0L }
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Whether a URI handed in by another app (ACTION_VIEW / ACTION_EDIT) may be opened.
     * Only `content://` is accepted: `file://` URIs are deprecated for sharing and would let
     * any app point SuperCut at paths only SuperCut itself can read or write.
     */
    fun isAcceptableIncoming(uri: Uri): Boolean = isContent(uri)

    /**
     * True when [file] lives in this app's private storage. Files there must never be
     * opened or overwritten on behalf of a URI handed in from outside.
     */
    fun isInsideAppStorage(context: Context, file: File): Boolean {
        val target = runCatching { file.canonicalPath }.getOrNull() ?: return true
        val roots = listOfNotNull(
            context.dataDir,
            context.filesDir,
            context.cacheDir,
            context.externalCacheDir,
            context.getExternalFilesDir(null)
        )
        return roots.any { root ->
            val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
            target == rootPath || target.startsWith(rootPath + File.separator)
        }
    }

    private const val DEFAULT_NAME = "video.mp4"
}
