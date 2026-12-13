package com.supercut.app.export

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile

class Mp4TimestampsTest {

    @TempDir
    lateinit var dir: File

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(8 + body.size)
            writeBytes(type)
            write(body)
        }
        return out.toByteArray()
    }

    /** Full box with version 0 (32-bit times) or 1 (64-bit times), plus some trailing fields. */
    private fun header(type: String, version: Int, creation: Long, modification: Long): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeByte(version)
            write(byteArrayOf(0, 0, 0))
            if (version == 0) {
                writeInt(creation.toInt())
                writeInt(modification.toInt())
            } else {
                writeLong(creation)
                writeLong(modification)
            }
            write(ByteArray(20) { 0x5A }) // timescale, duration etc. must stay untouched
        }
        return box(type, out.toByteArray())
    }

    private val mdatPayload = ByteArray(64) { it.toByte() }

    private fun writeMp4(muxerTime: Long): File {
        val trak = box(
            "trak",
            header("tkhd", 0, muxerTime, muxerTime) +
                box("mdia", header("mdhd", 1, muxerTime, muxerTime))
        )
        val bytes = box("ftyp", "isom".toByteArray()) +
            box("moov", header("mvhd", 0, muxerTime, muxerTime) + trak) +
            box("mdat", mdatPayload)
        return File(dir, "test.mp4").apply { writeBytes(bytes) }
    }

    private fun <T> withChannel(file: File, block: (java.nio.channels.FileChannel) -> T): T =
        RandomAccessFile(file, "rw").use { block(it.channel) }

    @Test
    fun `reads the movie header times`() {
        val file = writeMp4(muxerTime = 3_900_000_000L)
        val times = withChannel(file) { Mp4Timestamps.read(it) }
        assertEquals(Mp4Timestamps.Times(3_900_000_000L, 3_900_000_000L), times)
    }

    @Test
    fun `writes the original date into movie, track and media headers only`() {
        val file = writeMp4(muxerTime = 3_900_000_000L)
        val sizeBefore = file.length()
        val original = Mp4Timestamps.Times(creation = 3_700_000_000L, modification = 3_700_000_100L)

        val patched = withChannel(file) { Mp4Timestamps.write(it, original) }

        assertEquals(3, patched) // mvhd, tkhd, mdhd
        assertEquals(sizeBefore, file.length())
        assertEquals(original, withChannel(file) { Mp4Timestamps.read(it) })
        val bytes = file.readBytes()
        assertArrayEquals(mdatPayload, bytes.copyOfRange(bytes.size - mdatPayload.size, bytes.size))
        // The fields after the times (timescale, duration...) are unchanged.
        val untouched = bytes.toList().windowed(20).count { window -> window.all { it == 0x5A.toByte() } }
        assertEquals(3, untouched)
    }

    @Test
    fun `no moov box means nothing is read or written`() {
        val file = File(dir, "plain.bin").apply { writeBytes(box("mdat", mdatPayload)) }
        val before = file.readBytes()
        assertNull(withChannel(file) { Mp4Timestamps.read(it) })
        assertEquals(0, withChannel(file) { Mp4Timestamps.write(it, Mp4Timestamps.Times(1L, 1L)) })
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `unix and mp4 epochs convert both ways`() {
        val millis = 1_765_000_000_000L // Dec 2025
        assertEquals(millis, Mp4Timestamps.toUnixMillis(Mp4Timestamps.fromUnixMillis(millis)))
        assertEquals(0L, Mp4Timestamps.toUnixMillis(2_082_844_800L))
    }
}
