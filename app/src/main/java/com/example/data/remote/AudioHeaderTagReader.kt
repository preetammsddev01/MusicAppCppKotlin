package com.example.data.remote

import java.nio.charset.Charset
import kotlin.math.min

data class ParsedHeaderTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val trackNumber: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val embeddedArtworkBytes: ByteArray? = null
) {
    val hasBasicInfo: Boolean
        get() = !artist.isNullOrBlank() && !album.isNullOrBlank()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedHeaderTags) return false
        return title == other.title &&
            artist == other.artist &&
            album == other.album &&
            genre == other.genre &&
            trackNumber == other.trackNumber &&
            sampleRateHz == other.sampleRateHz &&
            bitDepth == other.bitDepth &&
            (embeddedArtworkBytes?.contentEquals(other.embeddedArtworkBytes ?: return false)
                ?: (other.embeddedArtworkBytes == null))
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + (album?.hashCode() ?: 0)
        result = 31 * result + (genre?.hashCode() ?: 0)
        result = 31 * result + trackNumber
        result = 31 * result + sampleRateHz
        result = 31 * result + bitDepth
        result = 31 * result + (embeddedArtworkBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Pure-Kotlin audio metadata reader supporting ID3v2.2/2.3/2.4, ID3v1, and FLAC
 * STREAMINFO/VORBIS_COMMENT/PICTURE metadata blocks from bounded prefix/tail byte slices.
 */
object AudioHeaderTagReader {

    private const val MAX_ARTWORK_BYTES = 2 * 1024 * 1024
    private val LATIN1: Charset = Charsets.ISO_8859_1
    private val UTF8: Charset = Charsets.UTF_8
    private val UTF16: Charset = Charsets.UTF_16
    private val UTF16BE: Charset = Charsets.UTF_16BE

    fun parsePrefix(bytes: ByteArray): ParsedHeaderTags? {
        if (bytes.size < 10) return null
        return when {
            bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte() -> parseId3v2(bytes)
            bytes[0] == 'f'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() &&
                bytes[3] == 'C'.code.toByte() -> parseFlac(bytes)
            else -> null
        }
    }

    fun parseId3v1(tailBytes: ByteArray): ParsedHeaderTags? {
        if (tailBytes.size < 128) return null
        val start = tailBytes.size - 128
        if (tailBytes[start] != 'T'.code.toByte() ||
            tailBytes[start + 1] != 'A'.code.toByte() ||
            tailBytes[start + 2] != 'G'.code.toByte()
        ) {
            return null
        }
        val title = readFixedLatin1(tailBytes, start + 3, 30)
        val artist = readFixedLatin1(tailBytes, start + 33, 30)
        val album = readFixedLatin1(tailBytes, start + 63, 30)
        // ID3v1.1 stores track number at byte 126 when byte 125 is zero
        val trackNum = if (tailBytes[start + 125].toInt() == 0) {
            tailBytes[start + 126].toInt() and 0xFF
        } else {
            0
        }
        if (title == null && artist == null && album == null) return null
        return ParsedHeaderTags(
            title = title,
            artist = artist,
            album = album,
            trackNumber = trackNum
        )
    }

    fun mergeTags(primary: ParsedHeaderTags?, fallback: ParsedHeaderTags?): ParsedHeaderTags? {
        if (primary == null) return fallback
        if (fallback == null) return primary
        return ParsedHeaderTags(
            title = primary.title ?: fallback.title,
            artist = primary.artist ?: fallback.artist,
            album = primary.album ?: fallback.album,
            genre = primary.genre ?: fallback.genre,
            trackNumber = if (primary.trackNumber > 0) primary.trackNumber else fallback.trackNumber,
            sampleRateHz = if (primary.sampleRateHz > 0) primary.sampleRateHz else fallback.sampleRateHz,
            bitDepth = if (primary.bitDepth > 0) primary.bitDepth else fallback.bitDepth,
            embeddedArtworkBytes = primary.embeddedArtworkBytes ?: fallback.embeddedArtworkBytes
        )
    }

    private fun parseId3v2(bytes: ByteArray): ParsedHeaderTags? {
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return null
        val flags = bytes[5].toInt() and 0xFF
        val tagSize = readSyncSafeInt(bytes, 6)
        if (tagSize <= 0) return null

        var pos = 10
        val tagEnd = min(bytes.size, 10 + tagSize)

        // Skip extended header if present (v2.3 / v2.4)
        if (majorVersion >= 3 && (flags and 0x40) != 0 && pos + 4 <= tagEnd) {
            val extSize = if (majorVersion == 4) readSyncSafeInt(bytes, pos) else readBigEndianInt(bytes, pos)
            if (extSize > 0) {
                pos += extSize
            }
        }

        var title: String? = null
        var artist: String? = null
        var albumArtist: String? = null
        var album: String? = null
        var genre: String? = null
        var trackNumber = 0
        var artwork: ByteArray? = null

        val headerSize = if (majorVersion == 2) 6 else 10
        while (pos + headerSize <= tagEnd) {
            if (bytes[pos].toInt() == 0) break // padding reached

            val frameId: String
            val frameSize: Int
            if (majorVersion == 2) {
                frameId = String(bytes, pos, 3, LATIN1)
                frameSize = ((bytes[pos + 3].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 4].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 5].toInt() and 0xFF)
            } else {
                frameId = String(bytes, pos, 4, LATIN1)
                frameSize = if (majorVersion == 4) {
                    readSyncSafeInt(bytes, pos + 4)
                } else {
                    readBigEndianInt(bytes, pos + 4)
                }
            }

            pos += headerSize
            if (frameSize <= 0) break
            if (pos + frameSize > tagEnd) break // truncated frame (e.g. large APIC exceeding prefix slice)

            when (frameId) {
                "TIT2", "TT2" -> title = title ?: decodeId3Text(bytes, pos, frameSize)
                "TPE1", "TP1" -> artist = artist ?: decodeId3Text(bytes, pos, frameSize)
                "TPE2", "TP2" -> albumArtist = albumArtist ?: decodeId3Text(bytes, pos, frameSize)
                "TALB", "TAL" -> album = album ?: decodeId3Text(bytes, pos, frameSize)
                "TCON", "TCO" -> genre = genre ?: decodeId3Text(bytes, pos, frameSize)?.let(::cleanId3Genre)
                "TRCK", "TRK" -> {
                    val rawTrack = decodeId3Text(bytes, pos, frameSize)
                    if (trackNumber == 0 && rawTrack != null) {
                        trackNumber = rawTrack.substringBefore('/').trim().toIntOrNull() ?: 0
                    }
                }
                "APIC" -> if (artwork == null) artwork = extractApicImage(bytes, pos, frameSize)
                "PIC" -> if (artwork == null) artwork = extractPicV22Image(bytes, pos, frameSize)
            }
            pos += frameSize
        }

        val resolvedArtist = artist ?: albumArtist
        if (title == null && resolvedArtist == null && album == null && artwork == null) return null
        return ParsedHeaderTags(
            title = title,
            artist = resolvedArtist,
            album = album,
            genre = genre,
            trackNumber = trackNumber,
            embeddedArtworkBytes = artwork
        )
    }

    private fun parseFlac(bytes: ByteArray): ParsedHeaderTags? {
        var pos = 4
        var title: String? = null
        var artist: String? = null
        var albumArtist: String? = null
        var album: String? = null
        var genre: String? = null
        var trackNumber = 0
        var sampleRateHz = 0
        var bitDepth = 0
        var artwork: ByteArray? = null

        while (pos + 4 <= bytes.size) {
            val headerByte = bytes[pos].toInt() and 0xFF
            val isLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val blockLength = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (blockLength < 0 || pos + blockLength > bytes.size) break

            when (blockType) {
                0 -> { // STREAMINFO
                    if (blockLength >= 18) {
                        val b10 = bytes[pos + 10].toInt() and 0xFF
                        val b11 = bytes[pos + 11].toInt() and 0xFF
                        val b12 = bytes[pos + 12].toInt() and 0xFF
                        val b13 = bytes[pos + 13].toInt() and 0xFF
                        sampleRateHz = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
                        bitDepth = (((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1
                    }
                }
                4 -> { // VORBIS_COMMENT
                    val comments = parseVorbisComments(bytes, pos, blockLength)
                    title = title ?: comments["TITLE"]
                    artist = artist ?: comments["ARTIST"]
                    albumArtist = albumArtist ?: comments["ALBUMARTIST"] ?: comments["ALBUM ARTIST"]
                    album = album ?: comments["ALBUM"]
                    genre = genre ?: comments["GENRE"]
                    if (trackNumber == 0) {
                        trackNumber = comments["TRACKNUMBER"]?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
                    }
                }
                6 -> { // PICTURE
                    if (artwork == null) {
                        artwork = extractFlacPicture(bytes, pos, blockLength)
                    }
                }
            }
            pos += blockLength
            if (isLast) break
        }

        val resolvedArtist = artist ?: albumArtist
        if (title == null && resolvedArtist == null && album == null && sampleRateHz == 0 && artwork == null) {
            return null
        }
        return ParsedHeaderTags(
            title = title,
            artist = resolvedArtist,
            album = album,
            genre = genre,
            trackNumber = trackNumber,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            embeddedArtworkBytes = artwork
        )
    }

    private fun parseVorbisComments(bytes: ByteArray, offset: Int, length: Int): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var pos = offset
        val end = offset + length
        if (pos + 4 > end) return map

        val vendorLen = readLittleEndianInt(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > end) return map
        pos += vendorLen

        val count = readLittleEndianInt(bytes, pos)
        pos += 4
        if (count <= 0 || count > 512) return map

        for (i in 0 until count) {
            if (pos + 4 > end) break
            val entryLen = readLittleEndianInt(bytes, pos)
            pos += 4
            if (entryLen <= 0 || pos + entryLen > end) break
            val entry = String(bytes, pos, entryLen, UTF8)
            pos += entryLen
            val eqIdx = entry.indexOf('=')
            if (eqIdx > 0 && eqIdx < entry.lastIndex) {
                val key = entry.substring(0, eqIdx).trim().uppercase()
                val value = entry.substring(eqIdx + 1).trim()
                if (value.isNotEmpty() && !map.containsKey(key)) {
                    map[key] = value
                }
            }
        }
        return map
    }

    private fun extractFlacPicture(bytes: ByteArray, offset: Int, length: Int): ByteArray? {
        var pos = offset
        val end = offset + length
        if (pos + 8 > end) return null
        pos += 4 // picture type
        val mimeLen = readBigEndianInt(bytes, pos)
        pos += 4 + mimeLen
        if (mimeLen < 0 || pos + 4 > end) return null
        val descLen = readBigEndianInt(bytes, pos)
        pos += 4 + descLen
        if (descLen < 0 || pos + 20 > end) return null
        pos += 16 // width, height, depth, colors
        val dataLen = readBigEndianInt(bytes, pos)
        pos += 4
        if (dataLen <= 0 || dataLen > MAX_ARTWORK_BYTES || pos + dataLen > end) return null
        return bytes.copyOfRange(pos, pos + dataLen)
    }

    private fun extractApicImage(bytes: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length < 4) return null
        val end = offset + length
        val encoding = bytes[offset].toInt() and 0xFF
        var pos = offset + 1
        // MIME type (null-terminated ISO-8859-1)
        val mimeEnd = findNullByte(bytes, pos, end)
        if (mimeEnd < 0 || mimeEnd + 2 >= end) return null
        pos = mimeEnd + 1
        pos += 1 // picture type byte
        // Description (null-terminated according to encoding)
        val descEnd = findNullTerminator(bytes, pos, end, encoding)
        if (descEnd < 0) return null
        pos = descEnd + if (encoding == 1 || encoding == 2) 2 else 1
        val imageLen = end - pos
        if (imageLen <= 0 || imageLen > MAX_ARTWORK_BYTES) return null
        return bytes.copyOfRange(pos, end)
    }

    private fun extractPicV22Image(bytes: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length < 6) return null
        val end = offset + length
        val encoding = bytes[offset].toInt() and 0xFF
        var pos = offset + 1 + 3 + 1 // encoding + 3-byte image format + picture type
        val descEnd = findNullTerminator(bytes, pos, end, encoding)
        if (descEnd < 0) return null
        pos = descEnd + if (encoding == 1 || encoding == 2) 2 else 1
        val imageLen = end - pos
        if (imageLen <= 0 || imageLen > MAX_ARTWORK_BYTES) return null
        return bytes.copyOfRange(pos, end)
    }

    private fun decodeId3Text(bytes: ByteArray, offset: Int, length: Int): String? {
        if (length <= 1) return null
        val encoding = bytes[offset].toInt() and 0xFF
        val start = offset + 1
        val len = length - 1
        val charset = when (encoding) {
            0 -> LATIN1
            1 -> UTF16
            2 -> UTF16BE
            3 -> UTF8
            else -> UTF8
        }
        val decoded = runCatching { String(bytes, start, len, charset) }.getOrNull() ?: return null
        return decoded
            .substringBefore('\u0000')
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun cleanId3Genre(raw: String): String {
        return raw.replace(Regex("""^\(\d+\)\s*"""), "").trim()
    }

    private fun readFixedLatin1(bytes: ByteArray, offset: Int, len: Int): String? {
        val raw = String(bytes, offset, len, LATIN1)
        return raw.substringBefore('\u0000').trim().takeIf { it.isNotEmpty() }
    }

    private fun findNullByte(bytes: ByteArray, start: Int, end: Int): Int {
        for (i in start until end) {
            if (bytes[i].toInt() == 0) return i
        }
        return -1
    }

    private fun findNullTerminator(bytes: ByteArray, start: Int, end: Int, encoding: Int): Int {
        return if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < end) {
                if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0) return i
                i += 2
            }
            -1
        } else {
            findNullByte(bytes, start, end)
        }
    }

    private fun readSyncSafeInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun readLittleEndianInt(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}
