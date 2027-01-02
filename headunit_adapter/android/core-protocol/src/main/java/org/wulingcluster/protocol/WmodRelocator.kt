package org.wulingcluster.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Parser & in-memory R_ARM_ABS32 relocator for F510S V1.19 .wmod RAM overlay bundles.
 */
object WmodRelocator {
    const val MAGIC = 0x444F4D57 // "WMOD"
    const val VERSION = 1
    const val HEADER_BYTES = 32

    data class Header(
        val entryOff: Int,
        val imageSize: Int,
        val memSize: Int,
        val rxHint: Int,
        val relocCount: Int,
    )

    data class Relocated(
        val image: ByteArray,
        val entryOff: Int,
        val crc32: Int,
    )

    fun parseHeader(wmod: ByteArray): Header? {
        if (wmod.size < HEADER_BYTES) return null
        val bb = ByteBuffer.wrap(wmod, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val ver = bb.int
        val entryOff = bb.int
        val imageSize = bb.int
        val memSize = bb.int
        val rxHint = bb.int
        val relocCount = bb.int
        bb.int // flags
        if (magic != MAGIC || ver != VERSION) return null
        if (entryOff < 0 || (entryOff and 3) != 0 || imageSize < 4 || entryOff >= imageSize) return null
        if (memSize < imageSize || rxHint < 0 || relocCount < 0) return null
        val imageOffset = HEADER_BYTES.toLong() + relocCount.toLong() * 4L
        if (imageOffset + imageSize.toLong() > wmod.size.toLong()) return null
        return Header(entryOff, imageSize, memSize, rxHint, relocCount)
    }

    fun relocate(wmod: ByteArray, loadAddr: Int): Relocated? {
        val hdr = parseHeader(wmod) ?: return null
        val imageOffset = HEADER_BYTES + hdr.relocCount * 4
        val image = wmod.copyOfRange(imageOffset, imageOffset + hdr.imageSize)
        val relBuf = ByteBuffer.wrap(wmod, HEADER_BYTES, hdr.relocCount * 4).order(ByteOrder.LITTLE_ENDIAN)
        val imgBuf = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until hdr.relocCount) {
            val off = relBuf.int
            if (off < 0 || (off and 3) != 0 || off + 4 > image.size) return null
            val cur = imgBuf.getInt(off)
            imgBuf.putInt(off, cur + loadAddr)
        }
        val crc = CRC32().apply { update(image) }.value.toInt()
        return Relocated(image = image, entryOff = hdr.entryOff, crc32 = crc)
    }
}
