package com.supercut.app.export

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Reads and rewrites the creation / modification times stored in an MP4's movie header
 * (`moov/mvhd`), track headers (`trak/tkhd`) and media headers (`trak/mdia/mdhd`).
 *
 * Android's media scanner takes a video's "date taken" from `mvhd`, and the muxers stamp
 * the export time there, so a replaced video would jump to today in the gallery. Copying the
 * original's times into the export keeps it where it was.
 *
 * Only fixed-size fields are overwritten in place: box sizes and offsets never change, so the
 * file's structure can't be damaged. Pure JVM code, unit-tested.
 */
object Mp4Timestamps {

    /** Seconds from the MP4 epoch (1904-01-01 UTC) to the Unix epoch (1970-01-01 UTC). */
    private const val EPOCH_OFFSET_S = 2_082_844_800L
    private const val MAX_UINT32 = 0xFFFF_FFFFL

    /** Times in MP4 seconds (since 1904-01-01 UTC). */
    data class Times(val creation: Long, val modification: Long)

    fun toUnixMillis(mp4Seconds: Long): Long = (mp4Seconds - EPOCH_OFFSET_S) * 1_000L

    fun fromUnixMillis(unixMillis: Long): Long = unixMillis / 1_000L + EPOCH_OFFSET_S

    /** The movie header's times, or null when there is no `mvhd` or its creation time is unset. */
    fun read(channel: FileChannel): Times? {
        val moov = children(channel, 0L, channel.size()).firstOrNull { it.type == "moov" } ?: return null
        val mvhd = children(channel, moov).firstOrNull { it.type == "mvhd" } ?: return null
        return readHeaderTimes(channel, mvhd)?.takeIf { it.creation > 0L }
    }

    /** Writes [times] into every movie, track and media header. Returns how many were updated. */
    fun write(channel: FileChannel, times: Times): Int {
        val moov = children(channel, 0L, channel.size()).firstOrNull { it.type == "moov" } ?: return 0
        var patched = 0
        for (box in children(channel, moov)) {
            when (box.type) {
                "mvhd" -> if (writeHeaderTimes(channel, box, times)) patched++
                "trak" -> for (trakChild in children(channel, box)) {
                    when (trakChild.type) {
                        "tkhd" -> if (writeHeaderTimes(channel, trakChild, times)) patched++
                        "mdia" -> children(channel, trakChild)
                            .filter { it.type == "mdhd" }
                            .forEach { if (writeHeaderTimes(channel, it, times)) patched++ }
                    }
                }
            }
        }
        return patched
    }

    private data class Box(val type: String, val contentStart: Long, val end: Long)

    private fun children(channel: FileChannel, parent: Box): List<Box> =
        children(channel, parent.contentStart, parent.end)

    private fun children(channel: FileChannel, start: Long, end: Long): List<Box> {
        val boxes = mutableListOf<Box>()
        var pos = start
        while (pos + 8 <= end) {
            val header = readBytes(channel, pos, 8) ?: break
            val size32 = header.int.toLong() and MAX_UINT32
            val type = String(ByteArray(4).also { header.get(it) }, Charsets.ISO_8859_1)
            var headerSize = 8L
            val size = when (size32) {
                0L -> end - pos // box runs to the end of its parent
                1L -> {
                    headerSize = 16L
                    readBytes(channel, pos + 8, 8)?.long ?: break
                }
                else -> size32
            }
            if (size < headerSize || pos + size > end) break // malformed: stop, change nothing
            boxes += Box(type, pos + headerSize, pos + size)
            pos += size
        }
        return boxes
    }

    /** Full-box layout: version(1) flags(3), then creation + modification (32-bit v0, 64-bit v1). */
    private fun readHeaderTimes(channel: FileChannel, box: Box): Times? {
        val version = readBytes(channel, box.contentStart, 1)?.get()?.toInt() ?: return null
        val fieldsAt = box.contentStart + 4
        return when (version) {
            0 -> readBytes(channel, fieldsAt, 8)?.let {
                Times(it.int.toLong() and MAX_UINT32, it.int.toLong() and MAX_UINT32)
            }
            1 -> readBytes(channel, fieldsAt, 16)?.let { Times(it.long, it.long) }
            else -> null
        }
    }

    private fun writeHeaderTimes(channel: FileChannel, box: Box, times: Times): Boolean {
        val version = readBytes(channel, box.contentStart, 1)?.get()?.toInt() ?: return false
        val fieldsAt = box.contentStart + 4
        val buffer = when (version) {
            0 -> {
                if (times.creation !in 0..MAX_UINT32 || times.modification !in 0..MAX_UINT32) return false
                ByteBuffer.allocate(8)
                    .putInt(times.creation.toInt())
                    .putInt(times.modification.toInt())
            }
            1 -> ByteBuffer.allocate(16).putLong(times.creation).putLong(times.modification)
            else -> return false
        }
        if (fieldsAt + buffer.capacity() > box.end) return false
        buffer.flip()
        var pos = fieldsAt
        while (buffer.hasRemaining()) {
            val written = channel.write(buffer, pos)
            if (written <= 0) return false
            pos += written
        }
        return true
    }

    private fun readBytes(channel: FileChannel, position: Long, count: Int): ByteBuffer? {
        val buffer = ByteBuffer.allocate(count)
        var pos = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, pos)
            if (read <= 0) return null
            pos += read
        }
        buffer.flip()
        return buffer
    }
}
