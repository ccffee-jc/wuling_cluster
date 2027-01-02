package org.wulingcluster.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WmodRelocatorTest {
    @Test
    fun `relocates ABS32 offsets and computes matching IEEE CRC32`() {
        val image = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0xE12FFF1E.toInt()) // bx lr
            .putInt(0x0000000C)         // reloc #0 -> points to +0x0C
            .putInt(0x20168D48)         // ROM symbol (not relocated)
            .putInt(0x00000004)         // reloc #1 -> points to +0x04
            .array()
        val relocs = intArrayOf(4, 12)
        val wmod = ByteBuffer.allocate(32 + relocs.size * 4 + image.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(WmodRelocator.MAGIC)
            .putInt(WmodRelocator.VERSION)
            .putInt(0)              // entryOff
            .putInt(image.size)     // imageSize
            .putInt(64)             // memSize
            .putInt(131072)         // rxHint
            .putInt(relocs.size)    // relocCount
            .putInt(0)              // flags
            .apply { relocs.forEach { putInt(it) } }
            .put(image)
            .array()

        val hdr = WmodRelocator.parseHeader(wmod)
        assertNotNull(hdr)
        assertEquals(16, hdr!!.imageSize)
        assertEquals(64, hdr.memSize)
        assertEquals(131072, hdr.rxHint)
        assertEquals(2, hdr.relocCount)

        val loadAddr = 0x22EA4D00
        val rel = WmodRelocator.relocate(wmod, loadAddr)
        assertNotNull(rel)
        val out = ByteBuffer.wrap(rel!!.image).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xE12FFF1E.toInt(), out.getInt(0))
        assertEquals(loadAddr + 0x0C, out.getInt(4))
        assertEquals(0x20168D48, out.getInt(8))
        assertEquals(loadAddr + 0x04, out.getInt(12))
        val expectedCrc = CRC32().apply { update(rel.image) }.value.toInt()
        assertEquals(expectedCrc, rel.crc32)
    }

    @Test
    fun `rejects invalid magic or misaligned entry`() {
        assertNull(WmodRelocator.parseHeader(ByteArray(16)))
        val bad = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(WmodRelocator.MAGIC).putInt(1).putInt(2) // misaligned entry_off=2
            .putInt(8).putInt(8).putInt(0).putInt(0).putInt(0)
            .putLong(0).array()
        assertNull(WmodRelocator.parseHeader(bad))
    }
}
