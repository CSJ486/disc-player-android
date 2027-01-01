package com.example.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Seekable random-access byte source abstraction.
 * Allows disc parsers and custom Media3 DataSources to work identically
 * across SAF content:// URIs, local Files, and in-memory test fixtures.
 */
interface RandomAccessSource : Closeable {
    val size: Long
    val name: String

    @Throws(IOException::class)
    fun read(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): Int

    @Throws(IOException::class)
    fun readExact(position: Long, length: Int): ByteArray {
        val safeLen = length.coerceAtLeast(0)
        val out = ByteArray(safeLen)
        var total = 0
        while (total < safeLen) {
            val read = read(position + total, out, total, safeLen - total)
            if (read <= 0) break
            total += read
        }
        return if (total == safeLen) out else out.copyOf(total)
    }
}

class ByteArrayRandomAccessSource(
    private val data: ByteArray,
    override val name: String = "memory.bin"
) : RandomAccessSource {
    override val size: Long get() = data.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= data.size || length <= 0) return -1
        val posInt = position.toInt()
        val toRead = minOf(length, data.size - posInt)
        System.arraycopy(data, posInt, buffer, offset, toRead)
        return toRead
    }

    override fun close() = Unit
}

class SafRandomAccessSource private constructor(
    private val pfd: ParcelFileDescriptor,
    private val fis: FileInputStream,
    private val channel: FileChannel,
    override val size: Long,
    override val name: String
) : RandomAccessSource {

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= size || length <= 0) return -1
        val bb = ByteBuffer.wrap(buffer, offset, length)
        return channel.read(bb, position)
    }

    override fun close() {
        try {
            channel.close()
        } catch (_: IOException) {
        }
        try {
            fis.close()
        } catch (_: IOException) {
        }
        try {
            pfd.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        @Throws(IOException::class)
        fun open(context: Context, uri: Uri, displayName: String? = null): SafRandomAccessSource {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Unable to open seekable file descriptor for URI: $uri")
            val fis = FileInputStream(pfd.fileDescriptor)
            val channel = fis.channel
            val size = try {
                val statSize = pfd.statSize
                if (statSize >= 0) statSize else channel.size()
            } catch (_: IOException) {
                channel.size()
            }
            val resolvedName = displayName ?: SafHelper.queryDisplayName(context, uri)
            return SafRandomAccessSource(pfd, fis, channel, size, resolvedName)
        }
    }
}
