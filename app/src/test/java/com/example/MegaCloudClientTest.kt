package com.example

import com.example.audio.EphemeralAudioCacheManager
import com.example.audio.TempPrepStatus
import com.example.data.model.TrackEntity
import com.example.data.remote.AdminServerConfig
import com.example.data.remote.MegaApiException
import com.example.data.remote.MegaCloudClient
import com.example.data.remote.MegaTrackLocator
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MegaCloudClientTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("aether_mega_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun encryptEcb(data: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data)
    }

    private fun encryptMegaAttr(jsonBody: String, aesKey: ByteArray): String {
        val raw = ("MEGA$jsonBody").toByteArray(Charsets.UTF_8)
        val paddedSize = ((raw.size + 15) / 16) * 16
        val padded = raw.copyOf(paddedSize)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(ByteArray(16)))
        return MegaCloudClient.base64UrlEncode(cipher.doFinal(padded))
    }

    private fun encryptCtr(plaintext: ByteArray, aesKey: ByteArray, ctrIv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(ctrIv))
        return cipher.doFinal(plaintext)
    }

    @Test
    fun `parses configured MEGA folder URL preserving share key fragment`() {
        val url = "https://mega.nz/folder/gEo13T4I#MLfscPgxDAo_EOta8lTeqQ"
        assertEquals(url, AdminServerConfig.DEFAULT_PUBLIC_BASE_URL)
        assertEquals(url, AdminServerConfig.baseUrl)
        assertEquals("", AdminServerConfig.catalogEndpoint)
        assertTrue(AdminServerConfig.directTrackEntries.isEmpty())
        assertTrue(MegaCloudClient.isMegaFolderUrl(url))

        val parsed = MegaCloudClient.parseFolderLink(url)
        assertNotNull(parsed)
        assertEquals("gEo13T4I", parsed!!.folderHandle)
        assertEquals(16, parsed.shareKey.size)
        assertEquals("MLfscPgxDAo_EOta8lTeqQ", MegaCloudClient.base64UrlEncode(parsed.shareKey))

        val legacy = MegaCloudClient.parseFolderLink("https://mega.nz/#F!gEo13T4I!MLfscPgxDAo_EOta8lTeqQ")
        assertNotNull(legacy)
        assertEquals("gEo13T4I", legacy!!.folderHandle)
        assertArrayEquals(parsed.shareKey, legacy.shareKey)

        assertNull(MegaCloudClient.parseFolderLink("https://music.example.com/library"))
    }

    @Test
    fun `Base64URL round trip matches arbitrary byte arrays`() {
        val sample = byteArrayOf(0, 1, 2, -1, -2, -128, 127, 62, 63, 42, 99, 12, 34, 56, 78, 90)
        val encoded = MegaCloudClient.base64UrlEncode(sample)
        assertFalse(encoded.contains('+'))
        assertFalse(encoded.contains('/'))
        assertFalse(encoded.contains('='))
        assertArrayEquals(sample, MegaCloudClient.base64UrlDecode(encoded))
    }

    @Test
    fun `parses MEGA folder tree response and decrypts nested album and track metadata`() {
        val folderUrl = "https://mega.nz/folder/gEo13T4I#MLfscPgxDAo_EOta8lTeqQ"
        val link = MegaCloudClient.parseFolderLink(folderUrl)!!

        val rootFolderKey = ByteArray(16) { (it + 1).toByte() }
        val albumFolderKey = ByteArray(16) { (it + 17).toByte() }
        val fileRawKey = ByteArray(32) { (it * 3 + 5).toByte() }
        val fileAesKey = MegaCloudClient.deriveFileAesKey(fileRawKey)

        val rootEncKey = MegaCloudClient.base64UrlEncode(encryptEcb(rootFolderKey, link.shareKey))
        val rootEncAttr = encryptMegaAttr("""{"n":"My HiRes Library"}""", rootFolderKey)

        val albumEncKey = MegaCloudClient.base64UrlEncode(encryptEcb(albumFolderKey, link.shareKey))
        val albumEncAttr = encryptMegaAttr("""{"n":"Kind of Blue"}""", albumFolderKey)

        val flacEncKey = MegaCloudClient.base64UrlEncode(encryptEcb(fileRawKey, link.shareKey))
        val flacEncAttr = encryptMegaAttr("""{"n":"01 - Miles Davis - So What (24bit 96kHz).flac"}""", fileAesKey)

        val coverRawKey = ByteArray(32) { (it + 33).toByte() }
        val coverAesKey = MegaCloudClient.deriveFileAesKey(coverRawKey)
        val coverEncKey = MegaCloudClient.base64UrlEncode(encryptEcb(coverRawKey, link.shareKey))
        val coverEncAttr = encryptMegaAttr("""{"n":"cover.jpg"}""", coverAesKey)

        val jsonPayload = """
            [
              {
                "f": [
                  {"h":"ROOT1","p":"","t":1,"k":"gEo13T4I:$rootEncKey","a":"$rootEncAttr"},
                  {"h":"ALB1","p":"ROOT1","t":1,"k":"gEo13T4I:$albumEncKey","a":"$albumEncAttr"},
                  {"h":"FLAC1","p":"ALB1","t":0,"s":123456,"k":"gEo13T4I:$flacEncKey","a":"$flacEncAttr"},
                  {"h":"IMG1","p":"ALB1","t":0,"s":4096,"k":"gEo13T4I:$coverEncKey","a":"$coverEncAttr"}
                ]
              }
            ]
        """.trimIndent()

        val tracks = MegaCloudClient.parseFolderTreeResponse(jsonPayload, link)
        assertEquals(1, tracks.size)
        val track = tracks[0]
        assertEquals("So What", track.title)
        assertEquals("Miles Davis", track.artist)
        assertEquals("Kind of Blue", track.album)
        assertEquals(1, track.trackNumber)
        assertEquals("FLAC", track.format)
        assertEquals(24, track.bitDepth)
        assertEquals(96000, track.sampleRateHz)
        assertTrue(MegaCloudClient.isMegaTrackUri(track.streamUrl))

        val locator = MegaCloudClient.parseTrackLocator(track.streamUrl)
        assertNotNull(locator)
        assertEquals("gEo13T4I", locator!!.folderHandle)
        assertEquals("FLAC1", locator.fileHandle)
        assertArrayEquals(fileRawKey, locator.rawFileKey)
    }

    @Test
    fun `maps MEGA API error codes and HTTP 509 bandwidth quota errors`() {
        val quotaError = MegaCloudClient.mapHttpError(509, "downloading audio from MEGA")
        assertTrue(quotaError.message!!.contains("quota", ignoreCase = true))

        try {
            MegaCloudClient.parseDownloadTargetResponse("[-17]")
            throw AssertionError("Expected MegaApiException for -17")
        } catch (e: MegaApiException) {
            assertEquals(-17, e.errorCode)
            assertTrue(e.message!!.contains("quota", ignoreCase = true))
        }

        val target = MegaCloudClient.parseDownloadTargetResponse("""[{"s":4096,"g":"https://dl.mega.co.nz/dl/abc123"}]""")
        assertEquals("https://dl.mega.co.nz/dl/abc123", target.url)
        assertEquals(4096L, target.sizeBytes)
    }

    @Test
    fun `EphemeralAudioCacheManager downloads and decrypts MEGA encrypted FLAC to private tmp cache`() = runTest {
        val rawFileKey = ByteArray(32) { (it * 7 + 1).toByte() }
        val locator = MegaTrackLocator(
            folderHandle = "gEo13T4I",
            fileHandle = "FILE99",
            rawFileKey = rawFileKey
        )
        val originalFlac = byteArrayOf(
            'f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(),
            0x00, 0x00, 0x00, 0x22, 0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x7F,
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
        )
        val ciphertext = encryptCtr(originalFlac, locator.aesKey, locator.ctrIv)

        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.startsWith(MegaCloudClient.MEGA_API_ENDPOINT) -> {
                        val apiResp = """[{"s":${ciphertext.size},"g":"https://dl.mega.example/dl/FILE99"}]"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/json")
                            .body(apiResp.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url == "https://dl.mega.example/dl/FILE99" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/octet-stream")
                            .body(ciphertext.toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }
                    else -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
            })
            .build()

        val manager = EphemeralAudioCacheManager(tempDir, client)
        val track = TrackEntity(
            id = "trk_mega_test",
            title = "Encrypted FLAC",
            artist = "Test Artist",
            album = "Test Album",
            albumArtUrl = null,
            streamUrl = locator.toUriString(),
            format = "FLAC",
            sampleRateHz = 96000,
            bitDepth = 24,
            bitrateKbps = 2400,
            durationMs = 10000L
        )

        val state = manager.prepareTrack(track)
        assertEquals(TempPrepStatus.READY, state.status)
        assertFalse(state.convertedToWav)
        assertEquals(state.localUri, manager.getReadyLocalUriForUrl(track.streamUrl))
        val decryptedFile = File(java.net.URI(state.localUri!!))
        assertTrue(decryptedFile.exists())
        assertArrayEquals(originalFlac, decryptedFile.readBytes())

        manager.clearAll()
        assertFalse(decryptedFile.exists())
        assertNull(manager.getReadyLocalUriForUrl(track.streamUrl))
    }
}
