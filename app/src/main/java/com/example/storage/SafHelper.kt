package com.example.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.IOException

data class SafFileEntry(
    val uri: Uri,
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val mimeType: String?
)

object SafHelper {
    fun takePersistableReadPermission(context: Context, uri: Uri): Boolean {
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val value = cursor.getString(idx)
                            if (!value.isNullOrBlank()) return value
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Untitled" } ?: "Untitled"
    }

    fun queryFileSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (idx >= 0 && !cursor.isNull(idx)) return cursor.getLong(idx)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return -1L
    }

    @Throws(IOException::class)
    fun readTextFile(context: Context, uri: Uri, maxBytes: Int = 2 * 1024 * 1024): String {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val buf = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < maxBytes) {
                val read = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            return out.toString(Charsets.UTF_8.name())
        } ?: throw IOException("Unable to read stream for URI: $uri")
    }

    @Throws(IOException::class)
    fun readBytesPrefix(context: Context, uri: Uri, maxBytes: Int = 512 * 1024): ByteArray {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val out = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = stream.read(out, total, maxBytes - total)
                if (read <= 0) break
                total += read
            }
            return if (total == maxBytes) out else out.copyOf(total)
        } ?: throw IOException("Unable to open stream for URI: $uri")
    }

    fun scanTree(
        context: Context,
        treeUri: Uri,
        maxDepth: Int = 5,
        maxEntries: Int = 2000
    ): Pair<String, List<SafFileEntry>> {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Cannot access selected folder.")
        val rootName = rootDoc.name ?: "Disc Folder"
        val entries = mutableListOf<SafFileEntry>()

        fun walk(doc: DocumentFile, prefix: String, depth: Int) {
            if (depth > maxDepth || entries.size >= maxEntries) return
            val children = try {
                doc.listFiles()
            } catch (_: Exception) {
                emptyArray()
            }
            for (child in children) {
                if (entries.size >= maxEntries) break
                val childName = child.name ?: continue
                val relPath = if (prefix.isEmpty()) childName else "$prefix/$childName"
                val isDir = child.isDirectory
                entries.add(
                    SafFileEntry(
                        uri = child.uri,
                        name = childName,
                        relativePath = relPath,
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else child.length().coerceAtLeast(0L),
                        lastModified = child.lastModified(),
                        mimeType = child.type
                    )
                )
                if (isDir) {
                    walk(child, relPath, depth + 1)
                }
            }
        }

        walk(rootDoc, "", 0)
        return rootName to entries
    }

    fun findSiblingFile(context: Context, fileUri: Uri, targetName: String): Uri? {
        return try {
            val doc = DocumentFile.fromSingleUri(context, fileUri)
            val parent = doc?.parentFile ?: return null
            parent.listFiles().firstOrNull { it.name.equals(targetName, ignoreCase = true) }?.uri
        } catch (_: Exception) {
            null
        }
    }
}
