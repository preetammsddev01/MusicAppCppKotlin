package com.example

import com.example.data.remote.MegaCloudClient
import com.example.data.remote.MegaCtrDecryptingInputStream
import com.example.data.remote.MegaDownloadTarget
import com.example.data.remote.MegaDownloadUrlCache
import com.example.data.remote.MegaTrackLocator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.ByteArrayInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MegaStreamingTest {

    /** Simulates hostile TCP fragmentation returning at most [maxChunkBytes] per read call. */
    private class FragmentedInputStream(
        delegate: InputStream,
        private val maxChunkBytes: Int
    ) : FilterInputStream(delegate) {
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            return super.read(b, off, minOf(len, maxChunkBytes))
        }
    }

    @Test
    fun urlCache_respectsTtlAndInvalidation() {
        var nowMs = 1_000L
        val cache = MegaDownloadUrlCache(ttlMs = 5_000L, clockMs = { nowMs })
        val rawKey = ByteArray(32) { it.toByte() }
        val locator = MegaTrackLocator("folderA", "file1", rawKey)
        val target = MegaDownloadTarget("https://gfs.mega.co.nz/dl/test", 123456L)

        assertNull(cache.get(locator))

        cache.put(locator, target)
        assertEquals(target, cache.get(locator))

        nowMs = 5_999L
        assertEquals(target, cache.get(locator))

        nowMs = 6_000L
        assertNull(cache.get(locator))

        cache.put(locator, target)
        cache.invalidate(locator)
        assertNull(cache.get(locator))
    }

    @Test
    fun ctrDecryptingStream_bitExactAcrossFragmentedPacketsAndEofTail() {
        val rawKey = ByteArray(32) { ((it * 37 + 11) and 0xFF).toByte() }
        // Size intentionally NOT divisible by 16 and > 2 full 64 KB keystream batches
        val plaintext = ByteArray(140_007) { ((it * 13 + (it ushr 8) * 7 + (it ushr 16) * 3) and 0xFF).toByte() }

        val encryptCipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(MegaCloudClient.deriveFileAesKey(rawKey), "AES"),
                IvParameterSpec(MegaCloudClient.deriveFileCtrIv(rawKey))
            )
        }
        val ciphertext = encryptCipher.doFinal(plaintext)

        // Stress-test hostile network chunking & unaligned caller read sizes
        val packetSizes = listOf(1, 3, 7, 13, 15, 16, 17, 1417, 4099)
        for (packetSize in packetSizes) {
            val source = FragmentedInputStream(ByteArrayInputStream(ciphertext), maxChunkBytes = packetSize)
            val decrypted = MegaCtrDecryptingInputStream(
                source = source,
                rawFileKey = rawKey,
                startBlockIndex = 0L,
                skipInBlock = 0
            ).use { stream ->
                val out = ByteArrayOutputStream(plaintext.size)
                val buf = ByteArray(packetSize)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            assertEquals("Length mismatch for packet size $packetSize", plaintext.size, decrypted.size)
            assertArrayEquals("Byte mismatch for packet size $packetSize", plaintext, decrypted)
        }
    }

    @Test
    fun ctrDecryptingStream_matchesFullStreamAcrossMidBlockAndBatchBoundaryOffsets() {
        val rawKey = ByteArray(32) { ((it * 29 + 5) and 0xFF).toByte() }
        val plaintext = ByteArray(140_007) { ((it * 17 + (it ushr 7) * 11) and 0xFF).toByte() }

        val encryptCipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(MegaCloudClient.deriveFileAesKey(rawKey), "AES"),
                IvParameterSpec(MegaCloudClient.deriveFileCtrIv(rawKey))
            )
        }
        val ciphertext = encryptCipher.doFinal(plaintext)

        // Offsets covering byte 0, mid-block, 64KB keystream refill boundary, and final partial block
        val offsets = listOf(0, 1, 7, 15, 16, 17, 1029, 65_535, 65_536, 65_543, 131_071, 131_072, 140_001)
        for (offset in offsets) {
            val blockIndex = offset / 16L
            val alignedStart = (blockIndex * 16L).toInt()
            val skipInBlock = offset - alignedStart
            val slice = ciphertext.copyOfRange(alignedStart, ciphertext.size)

            val decryptedTail = MegaCtrDecryptingInputStream(
                source = FragmentedInputStream(ByteArrayInputStream(slice), maxChunkBytes = 997),
                rawFileKey = rawKey,
                startBlockIndex = blockIndex,
                skipInBlock = skipInBlock
            ).use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4099)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }

            assertArrayEquals(
                "Mismatch at seek offset $offset",
                plaintext.copyOfRange(offset, plaintext.size),
                decryptedTail
            )
        }
    }
}
