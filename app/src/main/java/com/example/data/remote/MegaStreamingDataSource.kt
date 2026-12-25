package com.example.data.remote

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Deterministic, bit-exact AES-128-CTR stream decryptor positioned at an arbitrary byte offset.
 *
 * Uses block-aligned `AES/ECB/NoPadding` keystream batching (64 KB = 4096 exact 16-byte blocks)
 * XORed byte-for-byte against a buffered ciphertext stream. This eliminates JCE/Conscrypt
 * partial-block buffering quirks, prevents dropped tail bytes at EOF, and produces identical
 * plaintext regardless of TCP packet fragmentation or read chunk sizes.
 */
class MegaCtrDecryptingInputStream(
    source: InputStream,
    rawFileKey: ByteArray,
    startBlockIndex: Long,
    skipInBlock: Int
) : InputStream() {

    private val bufferedSource = BufferedInputStream(source, STREAM_BUFFER_SIZE)
    private val keySpec = SecretKeySpec(MegaCloudClient.deriveFileAesKey(rawFileKey), "AES")
    private val noncePrefix: ByteArray = rawFileKey.copyOfRange(16, 24)
    private val ecbCipher: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, keySpec)
    }

    private val counterBlocks = ByteArray(KEYSTREAM_BUFFER_SIZE)
    private val keystreamBuffer = ByteArray(KEYSTREAM_BUFFER_SIZE)
    private var ksPos = KEYSTREAM_BUFFER_SIZE
    private var ksLimit = KEYSTREAM_BUFFER_SIZE
    private var nextBlockIndex = startBlockIndex

    private val cipherBuffer = ByteArray(STREAM_BUFFER_SIZE)
    private var pendingSkip = skipInBlock.coerceAtLeast(0)
    private var eof = false

    override fun read(): Int {
        val single = ByteArray(1)
        val n = read(single, 0, 1)
        return if (n == -1) -1 else single[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (off < 0 || len < 0 || len > b.size - off) {
            throw IndexOutOfBoundsException("Invalid offset=$off length=$len for size=${b.size}")
        }
        if (eof) return -1

        while (pendingSkip > 0) {
            val toRead = minOf(pendingSkip, cipherBuffer.size)
            val n = readCipherAndXor(cipherBuffer, 0, toRead)
            if (n == -1) return -1
            pendingSkip -= n
        }

        return readCipherAndXor(b, off, len)
    }

    private fun readCipherAndXor(dest: ByteArray, destOffset: Int, maxLen: Int): Int {
        var total = 0
        while (total == 0) {
            val chunkSize = minOf(maxLen, cipherBuffer.size)
            val read = bufferedSource.read(cipherBuffer, 0, chunkSize)
            if (read < 0) {
                eof = true
                return -1
            }
            if (read == 0) continue

            var i = 0
            while (i < read) {
                if (ksPos >= ksLimit) {
                    refillKeystreamBatch()
                }
                val run = minOf(read - i, ksLimit - ksPos)
                for (j in 0 until run) {
                    val plain = (cipherBuffer[i + j].toInt() and 0xFF) xor
                        (keystreamBuffer[ksPos + j].toInt() and 0xFF)
                    dest[destOffset + total + j] = plain.toByte()
                }
                i += run
                ksPos += run
                total += run
            }
        }
        return total
    }

    private fun refillKeystreamBatch() {
        var blockOffset = 0
        var counter = nextBlockIndex
        while (blockOffset < counterBlocks.size) {
            System.arraycopy(noncePrefix, 0, counterBlocks, blockOffset, 8)
            var c = counter
            for (byteIdx in 15 downTo 8) {
                counterBlocks[blockOffset + byteIdx] = (c and 0xFFL).toByte()
                c = c ushr 8
            }
            counter++
            blockOffset += 16
        }
        nextBlockIndex = counter

        val produced = ecbCipher.doFinal(counterBlocks, 0, counterBlocks.size, keystreamBuffer, 0)
        ksPos = 0
        ksLimit = produced
    }

    override fun close() {
        bufferedSource.close()
    }

    companion object {
        const val KEYSTREAM_BUFFER_SIZE = 64 * 1024 // Exact multiple of 16 (4096 AES blocks)
        const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}

/**
 * Seekable Media3 [DataSource] that streams and decrypts `mega://` tracks on the fly
 * using HTTP Range requests + block-aligned AES-128-CTR keystream XOR.
 *
 * Includes automatic mid-stream reconnect from the exact decrypted byte offset if a
 * connection closes early or drops momentarily, preventing missing audio frames.
 */
@OptIn(UnstableApi::class)
class MegaStreamingDataSource(
    private val okHttpClient: OkHttpClient,
    private val urlCache: MegaDownloadUrlCache
) : BaseDataSource(/* isNetwork = */ true) {

    private var activeUri: Uri? = null
    private var activeLocator: MegaTrackLocator? = null
    private var activeResponse: Response? = null
    private var decryptStream: InputStream? = null
    private var currentFileOffset: Long = 0L
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var requestedLength: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        activeUri = uri
        val locator = MegaCloudClient.parseTrackLocator(uri.toString())
            ?: throw InvalidAudioStreamException("Invalid MEGA audio track locator.")
        activeLocator = locator

        transferInitializing(dataSpec)

        currentFileOffset = dataSpec.position.coerceAtLeast(0L)
        requestedLength = dataSpec.length

        val totalFileSize = openStreamAtOffset(
            locator = locator,
            startOffset = currentFileOffset,
            lengthLimit = requestedLength
        )

        bytesRemaining = when {
            requestedLength != C.LENGTH_UNSET.toLong() -> requestedLength
            totalFileSize > 0L -> (totalFileSize - currentFileOffset).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val locator = activeLocator ?: return C.RESULT_END_OF_INPUT

        val maxRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), bytesRemaining).toInt()
        } else {
            length
        }

        var reconnectAttempts = 0
        while (true) {
            val stream = decryptStream
            if (stream == null) {
                if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS || bytesRemaining <= 0L) {
                    return C.RESULT_END_OF_INPUT
                }
                reconnectAttempts++
                openStreamAtOffset(locator, currentFileOffset, bytesRemaining)
                continue
            }

            try {
                val bytesRead = stream.read(buffer, offset, maxRead)
                if (bytesRead == -1) {
                    if (bytesRemaining > 0L) {
                        // Early EOF from CDN/network before expected length — resume transparently.
                        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
                            throw IOException("MEGA audio stream ended prematurely at byte $currentFileOffset.")
                        }
                        reconnectAttempts++
                        closeCurrentStreamOnly()
                        openStreamAtOffset(locator, currentFileOffset, bytesRemaining)
                        continue
                    }
                    return C.RESULT_END_OF_INPUT
                }

                currentFileOffset += bytesRead
                if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                    bytesRemaining -= bytesRead
                }
                bytesTransferred(bytesRead)
                return bytesRead
            } catch (e: IOException) {
                if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
                    throw e
                }
                reconnectAttempts++
                closeCurrentStreamOnly()
                openStreamAtOffset(locator, currentFileOffset, bytesRemaining)
            }
        }
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        activeUri = null
        activeLocator = null
        closeCurrentStreamOnly()
        bytesRemaining = C.LENGTH_UNSET.toLong()
        requestedLength = C.LENGTH_UNSET.toLong()
        currentFileOffset = 0L
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun openStreamAtOffset(
        locator: MegaTrackLocator,
        startOffset: Long,
        lengthLimit: Long
    ): Long {
        val blockIndex = startOffset / 16L
        val alignedStart = blockIndex * 16L
        val skipInBlock = (startOffset - alignedStart).toInt()
        val rangeEnd = if (lengthLimit != C.LENGTH_UNSET.toLong() && lengthLimit > 0L) {
            alignedStart + skipInBlock + lengthLimit - 1L
        } else {
            -1L
        }

        val openResult = openWithRefreshRetry(
            locator = locator,
            alignedStart = alignedStart,
            rangeEnd = rangeEnd
        )
        val response = openResult.response
        val target = openResult.target
        activeResponse = response

        val body = response.body ?: run {
            closeCurrentStreamOnly()
            throw IOException("Empty MEGA audio stream body.")
        }

        val rawInput = body.byteStream()
        if (response.code == 200 && alignedStart > 0L) {
            var remainingSkip = alignedStart
            val sink = ByteArray(16 * 1024)
            while (remainingSkip > 0L) {
                val n = rawInput.read(sink, 0, minOf(sink.size.toLong(), remainingSkip).toInt())
                if (n <= 0) {
                    closeCurrentStreamOnly()
                    throw IOException("Unexpected end of stream while seeking into MEGA audio.")
                }
                remainingSkip -= n
            }
        }

        val totalFileSize = resolveTotalFileSize(response, target, alignedStart)
        decryptStream = MegaCtrDecryptingInputStream(
            source = rawInput,
            rawFileKey = locator.rawFileKey,
            startBlockIndex = blockIndex,
            skipInBlock = skipInBlock
        )
        return totalFileSize
    }

    private data class OpenResult(
        val response: Response,
        val target: MegaDownloadTarget
    )

    private fun openWithRefreshRetry(
        locator: MegaTrackLocator,
        alignedStart: Long,
        rangeEnd: Long
    ): OpenResult {
        var forceRefresh = false
        repeat(2) { attempt ->
            val target = urlCache.resolve(okHttpClient, locator, forceRefresh = forceRefresh)
            val rangeHeader = if (rangeEnd >= alignedStart) {
                "bytes=$alignedStart-$rangeEnd"
            } else {
                "bytes=$alignedStart-"
            }
            val request = Request.Builder()
                .url(target.url)
                .get()
                .header("Range", rangeHeader)
                .build()

            val response = okHttpClient.newCall(request).execute()
            if (response.isSuccessful) {
                return OpenResult(response, target)
            }

            val code = response.code
            response.close()
            if ((code == 403 || code == 410) && attempt == 0) {
                urlCache.invalidate(locator)
                forceRefresh = true
                return@repeat
            }
            throw MegaCloudClient.mapHttpError(code, "streaming audio from MEGA")
        }
        throw MegaApiException(message = "Unable to open MEGA audio stream after refreshing link.")
    }

    private fun resolveTotalFileSize(
        response: Response,
        target: MegaDownloadTarget,
        alignedStart: Long
    ): Long {
        val contentRange = response.header("Content-Range")
        if (!contentRange.isNullOrBlank()) {
            val totalPart = contentRange.substringAfter('/', "").trim()
            totalPart.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        if (target.sizeBytes > 0L) return target.sizeBytes
        val bodyLength = response.body?.contentLength() ?: -1L
        if (bodyLength > 0L) {
            return if (response.code == 206) alignedStart + bodyLength else bodyLength
        }
        return -1L
    }

    private fun closeCurrentStreamOnly() {
        runCatching { decryptStream?.close() }
        decryptStream = null
        runCatching { activeResponse?.close() }
        activeResponse = null
    }

    class Factory(
        private val okHttpClient: OkHttpClient,
        private val urlCache: MegaDownloadUrlCache
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            MegaStreamingDataSource(okHttpClient = okHttpClient, urlCache = urlCache)
    }

    companion object {
        private const val MAX_RECONNECT_ATTEMPTS = 2
    }
}
