package com.nostr.torinos.network

import com.nostr.torinos.chat.stripJpegMetadata
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UploadMediaBytesTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return b(0xFF, marker, len shr 8, len and 0xFF) + payload
    }

    private val soi = b(0xFF, 0xD8)
    private val eoi = b(0xFF, 0xD9)
    private val jfif = segment(0xE0, "JFIF".encodeToByteArray() + b(0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
    private val dqt = segment(0xDB, b(0, 1, 2, 3))
    // 幅 40・高さ 30。
    private val sof = segment(0xC0, b(8, 0, 30, 0, 40, 1, 1, 0x11, 0))
    private val sos = segment(0xDA, b(1, 1, 0, 0, 0x3F, 0)) + b(0x12, 0x34, 0x56)

    /** 向きと、位置情報の代わりの項目を持つ EXIF（リトルエンディアン）。 */
    private fun exifLittleEndian(orientation: Int): ByteArray = segment(
        0xE1,
        "Exif".encodeToByteArray() + b(0, 0) +
            b(0x49, 0x49, 0x2A, 0x00, 0x08, 0, 0, 0) +
            b(2, 0) +
            b(0x12, 0x01, 3, 0, 1, 0, 0, 0, orientation, 0, 0, 0) +
            b(0x25, 0x88, 4, 0, 1, 0, 0, 0, 0x26, 0, 0, 0) +
            b(0, 0, 0, 0),
    )

    @Test
    fun removesExifButKeepsRotation() {
        val input = soi + jfif + exifLittleEndian(6) + dqt + sof + sos + eoi
        val sanitized = sanitizeJpegForUpload(input)

        assertEquals(6, readJpegExifOrientation(sanitized))
        // 向き以外の項目（GPS の位置）は残らない。
        val withoutExif = stripJpegMetadata(sanitized)
        assertContentEquals(soi + jfif + dqt + sof + sos + eoi, withoutExif)
        assertEquals(soi.size + jfif.size + 36 + dqt.size + sof.size + sos.size + eoi.size, sanitized.size)
    }

    @Test
    fun uprightPhotoLosesWholeExif() {
        val input = soi + jfif + exifLittleEndian(1) + dqt + sof + sos + eoi
        assertContentEquals(soi + jfif + dqt + sof + sos + eoi, sanitizeJpegForUpload(input))
    }

    @Test
    fun keepsIccProfileSoColorsDoNotShift() {
        val icc = segment(0xE2, "ICC_PROFILE".encodeToByteArray() + b(0, 1, 1, 9, 9))
        val comment = segment(0xFE, "hello".encodeToByteArray())
        val input = soi + jfif + exifLittleEndian(1) + icc + comment + dqt + sof + sos + eoi
        assertContentEquals(soi + jfif + icc + dqt + sof + sos + eoi, sanitizeJpegForUpload(input))
    }

    @Test
    fun nonJpegIsUnchanged() {
        val png = b(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        assertContentEquals(png, sanitizeJpegForUpload(png))
    }

    @Test
    fun readsJpegDimensionsAndSwapsForRotation() {
        assertEquals(40 to 30, readImageDimensions(soi + jfif + dqt + sof + sos + eoi))
        assertEquals(30 to 40, readImageDimensions(soi + jfif + exifLittleEndian(6) + dqt + sof + sos + eoi))
    }

    @Test
    fun readsPngDimensions() {
        val png = b(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            b(0, 0, 0, 13) + "IHDR".encodeToByteArray() +
            b(0, 0, 1, 0x2C, 0, 0, 0, 0xC8) + b(8, 6, 0, 0, 0)
        assertEquals(300 to 200, readImageDimensions(png))
    }

    @Test
    fun unknownFormatHasNoDimensions() {
        assertNull(readImageDimensions(b(0x47, 0x49, 0x46, 0x38)))
    }
}
