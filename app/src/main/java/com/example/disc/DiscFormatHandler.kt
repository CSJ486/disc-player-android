package com.example.disc

import android.content.Context
import android.net.Uri
import com.example.storage.RandomAccessSource
import com.example.storage.SafFileEntry

/**
 * Contract separating each optical disc format handler from the playback engine and UI.
 */
interface DiscFormatHandler {
    val formatId: String

    fun canHandleDirectory(entries: List<SafFileEntry>): Boolean = false

    suspend fun parseDirectory(
        context: Context,
        treeUri: Uri,
        rootName: String,
        entries: List<SafFileEntry>
    ): DiscParseResult? = null

    fun canHandleImageEntries(fileName: String, entries: List<DiscEntry>): Boolean = false

    suspend fun parseImage(
        context: Context,
        uri: Uri,
        source: RandomAccessSource,
        fileName: String,
        imageFormat: DiscImageFormat,
        filesystem: FilesystemType,
        volumeId: String,
        systemId: String,
        publisherId: String,
        sectorSize: Int,
        dataOffset: Int,
        entries: List<DiscEntry>
    ): DiscParseResult? = null
}
