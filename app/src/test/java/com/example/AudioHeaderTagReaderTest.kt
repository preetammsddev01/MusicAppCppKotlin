package com.example

import com.example.data.model.TrackEntity
import com.example.data.remote.AudioHeaderTagReader
import com.example.data.remote.FlexibleTrackParser
import com.example.ui.viewmodel.groupIntoAlbums
import com.example.ui.viewmodel.groupIntoArtists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AudioHeaderTagReaderTest {

    @Test
    fun parsesId3v23TextFramesAndTrackNumber() {
        val bos = ByteArrayOutputStream()
        val frames = ByteArrayOutputStream()
        writeId3v23TextFrame(frames, "TIT2", "Kesariya")
        writeId3v23TextFrame(frames, "TPE1", "Arijit Singh")
        writeId3v23TextFrame(frames, "TALB", "Brahmastra")
        writeId3v23TextFrame(frames, "TRCK", "3/10")
        val frameBytes = frames.toByteArray()

        bos.write("ID3".toByteArray(Charsets.ISO_8859_1))
        bos.write(3) // v2.3
        bos.write(0) // revision
        bos.write(0) // flags
        bos.write(toSyncSafe(frameBytes.size))
        bos.write(frameBytes)

        val parsed = AudioHeaderTagReader.parsePrefix(bos.toByteArray())
        assertNotNull(parsed)
        assertEquals("Kesariya", parsed!!.title)
        assertEquals("Arijit Singh", parsed.artist)
        assertEquals("Brahmastra", parsed.album)
        assertEquals(3, parsed.trackNumber)
        assertTrue(parsed.hasBasicInfo)
    }

    @Test
    fun parsesId3v1TailTags() {
        val tail = ByteArray(128)
        System.arraycopy("TAG".toByteArray(Charsets.ISO_8859_1), 0, tail, 0, 3)
        System.arraycopy("Midnight City".toByteArray(Charsets.ISO_8859_1), 0, tail, 3, 13)
        System.arraycopy("M83".toByteArray(Charsets.ISO_8859_1), 0, tail, 33, 3)
        System.arraycopy("Hurry Up".toByteArray(Charsets.ISO_8859_1), 0, tail, 63, 8)
        tail[125] = 0
        tail[126] = 2

        val parsed = AudioHeaderTagReader.parseId3v1(tail)
        assertNotNull(parsed)
        assertEquals("Midnight City", parsed!!.title)
        assertEquals("M83", parsed.artist)
        assertEquals("Hurry Up", parsed.album)
        assertEquals(2, parsed.trackNumber)
    }

    @Test
    fun parsesFlacStreamInfoAndVorbisComments() {
        val bos = ByteArrayOutputStream()
        bos.write("fLaC".toByteArray(Charsets.ISO_8859_1))

        // STREAMINFO (type 0, not last, 34 bytes)
        val streamInfo = ByteArray(34)
        // Encode 96000 Hz (0x17700) and 24-bit (bps-1 = 23 = 0x17)
        streamInfo[10] = 0x17
        streamInfo[11] = 0x70
        streamInfo[12] = 0x01 // lower 4 bits of sampleRate = 0, top 1 bit of bps-1 = 1 (23 = 1_0111)
        streamInfo[13] = 0x70 // lower 4 bits of bps-1 = 0111
        bos.write(0x00)
        bos.write(byteArrayOf(0, 0, streamInfo.size.toByte()))
        bos.write(streamInfo)

        // VORBIS_COMMENT (type 4, last block)
        val vc = ByteArrayOutputStream()
        val vendor = "Aether".toByteArray(Charsets.UTF_8)
        writeLeInt(vc, vendor.size)
        vc.write(vendor)
        val entries = listOf(
            "TITLE=So What",
            "ARTIST=Miles Davis",
            "ALBUM=Kind of Blue",
            "TRACKNUMBER=1/5"
        )
        writeLeInt(vc, entries.size)
        entries.forEach { e ->
            val eb = e.toByteArray(Charsets.UTF_8)
            writeLeInt(vc, eb.size)
            vc.write(eb)
        }
        val vcBytes = vc.toByteArray()
        bos.write(0x84) // last block + type 4
        bos.write(byteArrayOf(0, 0, vcBytes.size.toByte()))
        bos.write(vcBytes)

        val parsed = AudioHeaderTagReader.parsePrefix(bos.toByteArray())
        assertNotNull(parsed)
        assertEquals(96000, parsed!!.sampleRateHz)
        assertEquals(24, parsed.bitDepth)
        assertEquals("So What", parsed.title)
        assertEquals("Miles Davis", parsed.artist)
        assertEquals("Kind of Blue", parsed.album)
        assertEquals(1, parsed.trackNumber)
    }

    @Test
    fun parsesImprovedFilenamesAndSortsFallbackBucketsLast() {
        val compact = FlexibleTrackParser.buildTrackFromUrl(
            rawUrlOrFilename = "Arijit_Singh-Tum_Hi_Ho.mp3",
            baseUrl = "https://mega.local",
            index = 0
        )!!
        assertEquals("Arijit Singh", compact.artist)
        assertEquals("Tum Hi Ho", compact.title)

        val fromMovie = FlexibleTrackParser.buildTrackFromUrl(
            rawUrlOrFilename = "Arijit Singh - Kesariya (From Brahmastra) [320 kbps].mp3",
            baseUrl = "https://mega.local",
            index = 1
        )!!
        assertEquals("Arijit Singh", fromMovie.artist)
        assertEquals("Kesariya", fromMovie.title)
        assertEquals("Brahmastra", fromMovie.album)

        val splitFolder = FlexibleTrackParser.buildTrackFromUrl(
            rawUrlOrFilename = "Pink Floyd - Wish You Were Here/01 - Shine On.flac",
            baseUrl = "https://mega.local",
            index = 2
        )!!
        assertEquals("Pink Floyd", splitFolder.artist)
        assertEquals("Wish You Were Here", splitFolder.album)
        assertEquals("Shine On", splitFolder.title)

        val unknownTrack = TrackEntity(
            id = "u1",
            title = "Loose Track",
            artist = "Unknown Artist",
            album = "Singles & Loose Tracks",
            albumArtUrl = null,
            streamUrl = "mega://folder/a/b#c",
            format = "MP3",
            sampleRateHz = 44100,
            bitDepth = 0,
            bitrateKbps = 320,
            durationMs = 0L
        )
        val albums = listOf(unknownTrack, fromMovie, splitFolder).groupIntoAlbums()
        assertEquals("Brahmastra", albums[0].name)
        assertEquals("Wish You Were Here", albums[1].name)
        assertEquals("Singles & Loose Tracks", albums.last().name)

        val artists = listOf(unknownTrack, fromMovie, splitFolder).groupIntoArtists()
        assertEquals("Arijit Singh", artists[0].name)
        assertEquals("Pink Floyd", artists[1].name)
        assertEquals("Unknown Artist", artists.last().name)
    }

    private fun writeId3v23TextFrame(out: ByteArrayOutputStream, frameId: String, text: String) {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        val size = 1 + textBytes.size
        out.write(frameId.toByteArray(Charsets.ISO_8859_1))
        out.write(
            byteArrayOf(
                ((size ushr 24) and 0xFF).toByte(),
                ((size ushr 16) and 0xFF).toByte(),
                ((size ushr 8) and 0xFF).toByte(),
                (size and 0xFF).toByte(),
                0,
                0
            )
        )
        out.write(3) // UTF-8
        out.write(textBytes)
    }

    private fun toSyncSafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
