package com.example.data.remote

import com.example.data.model.TrackEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MegaApiException(
    val errorCode: Int? = null,
    val httpCode: Int? = null,
    message: String
) : IOException(message)

data class MegaFolderLink(
    val folderHandle: String,
    val shareKey: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MegaFolderLink) return false
        return folderHandle == other.folderHandle && shareKey.contentEquals(other.shareKey)
    }

    override fun hashCode(): Int {
        var result = folderHandle.hashCode()
        result = 31 * result + shareKey.contentHashCode()
        return result
    }
}

data class MegaTrackLocator(
    val folderHandle: String,
    val fileHandle: String,
    val rawFileKey: ByteArray
) {
    val aesKey: ByteArray
        get() = MegaCloudClient.deriveFileAesKey(rawFileKey)

    val ctrIv: ByteArray
        get() = MegaCloudClient.deriveFileCtrIv(rawFileKey)

    fun toUriString(): String =
        "${MegaCloudClient.MEGA_URI_PREFIX}$folderHandle/$fileHandle#${MegaCloudClient.base64UrlEncode(rawFileKey)}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MegaTrackLocator) return false
        return folderHandle == other.folderHandle &&
            fileHandle == other.fileHandle &&
            rawFileKey.contentEquals(other.rawFileKey)
    }

    override fun hashCode(): Int {
        var result = folderHandle.hashCode()
        result = 31 * result + fileHandle.hashCode()
        result = 31 * result + rawFileKey.contentHashCode()
        return result
    }
}

data class MegaDownloadTarget(
    val url: String,
    val sizeBytes: Long
)

object MegaCloudClient {

    const val MEGA_API_ENDPOINT = "https://g.api.mega.co.nz/cs"
    const val MEGA_URI_PREFIX = "mega://folder/"

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val requestSequence = AtomicLong(1L)

    private val MODERN_FOLDER_REGEX = Regex(
        """^https?://(?:www\.)?mega\.(?:nz|co\.nz)/folder/([A-Za-z0-9_-]+)(?:/(?:file|folder)/[A-Za-z0-9_-]+)?#([A-Za-z0-9_-]+)""",
        setOf(RegexOption.IGNORE_CASE)
    )
    private val LEGACY_FOLDER_REGEX = Regex(
        """^https?://(?:www\.)?mega\.(?:nz|co\.nz)/#F!([A-Za-z0-9_-]+)!([A-Za-z0-9_-]+)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun isMegaFolderUrl(url: String?): Boolean = parseFolderLink(url) != null

    fun isMegaTrackUri(uri: String?): Boolean =
        uri != null && uri.startsWith(MEGA_URI_PREFIX, ignoreCase = true)

    fun parseFolderLink(rawUrl: String?): MegaFolderLink? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val match = MODERN_FOLDER_REGEX.find(trimmed) ?: LEGACY_FOLDER_REGEX.find(trimmed) ?: return null
        val handle = match.groupValues[1]
        val keyBytes = runCatching { base64UrlDecode(match.groupValues[2]) }.getOrNull() ?: return null
        if (keyBytes.size != 16) return null
        return MegaFolderLink(folderHandle = handle, shareKey = keyBytes)
    }

    fun parseTrackLocator(uri: String?): MegaTrackLocator? {
        if (!isMegaTrackUri(uri)) return null
        val body = uri!!.substring(MEGA_URI_PREFIX.length)
        val pathPart = body.substringBefore('#')
        val fragment = body.substringAfter('#', "")
        if (fragment.isEmpty()) return null
        val segments = pathPart.split('/').filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val folderHandle = segments[0]
        val fileHandle = segments[1]
        val rawKey = runCatching { base64UrlDecode(fragment) }.getOrNull() ?: return null
        if (rawKey.size != 32) return null
        return MegaTrackLocator(
            folderHandle = folderHandle,
            fileHandle = fileHandle,
            rawFileKey = rawKey
        )
    }

    fun fetchFolderTracks(
        client: OkHttpClient,
        folderUrl: String
    ): List<TrackEntity> {
        val link = parseFolderLink(folderUrl)
            ?: throw MegaApiException(message = "Invalid MEGA shared folder URL.")

        val seq = requestSequence.getAndIncrement()
        val apiUrl = "$MEGA_API_ENDPOINT?id=$seq&n=${link.folderHandle}"
        val bodyJson = """[{"a":"f","c":1,"ca":1,"r":1}]"""
        val request = Request.Builder()
            .url(apiUrl)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()

        val rawResponse = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, "listing MEGA folder")
            }
            response.body?.string().orEmpty()
        }

        return parseFolderTreeResponse(rawResponse, link)
    }

    internal fun parseFolderTreeResponse(
        rawResponse: String,
        link: MegaFolderLink
    ): List<TrackEntity> {
        val trimmed = rawResponse.trim()
        if (trimmed.isEmpty()) {
            throw MegaApiException(message = "MEGA returned an empty folder response.")
        }

        val rootElement = runCatching { json.parseToJsonElement(trimmed) }.getOrElse {
            throw MegaApiException(message = "MEGA returned an unexpected folder response.")
        }

        extractApiErrorCode(rootElement)?.let { code ->
            throw MegaApiException(errorCode = code, message = mapMegaErrorCode(code))
        }

        val array = rootElement as? JsonArray
            ?: throw MegaApiException(message = "MEGA folder response was not a valid list.")
        val firstObj = array.firstOrNull() as? JsonObject
            ?: throw MegaApiException(message = "MEGA folder response contained no entries.")
        val nodesArray = firstObj["f"] as? JsonArray
            ?: throw MegaApiException(message = "No files were found in the MEGA shared folder.")

        data class RawNode(
            val handle: String,
            val parentHandle: String,
            val type: Int,
            val sizeBytes: Long,
            val encryptedKeyField: String,
            val encryptedAttr: String
        )

        val rawNodes = nodesArray.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val handle = obj.stringField("h") ?: return@mapNotNull null
            val parent = obj.stringField("p").orEmpty()
            val type = obj.intField("t") ?: return@mapNotNull null
            val size = obj.longField("s") ?: 0L
            val k = obj.stringField("k").orEmpty()
            val a = obj.stringField("a").orEmpty()
            RawNode(handle, parent, type, size, k, a)
        }

        if (rawNodes.isEmpty()) return emptyList()

        val rootFolderHandle = rawNodes.firstOrNull { it.type == 1 && rawNodes.none { other -> other.handle == it.parentHandle } }?.handle
            ?: link.folderHandle

        val folderNamesByHandle = HashMap<String, String>()
        val parentByHandle = HashMap<String, String>()
        rawNodes.forEach { node ->
            parentByHandle[node.handle] = node.parentHandle
            if (node.type == 1 && node.encryptedKeyField.isNotEmpty() && node.encryptedAttr.isNotEmpty()) {
                val decryptedFolder = decryptNodeKeyAndName(
                    encryptedKeyField = node.encryptedKeyField,
                    encryptedAttr = node.encryptedAttr,
                    shareKey = link.shareKey,
                    preferredOwnerHandles = listOf(link.folderHandle, rootFolderHandle),
                    isFile = false
                )
                if (decryptedFolder != null && decryptedFolder.name.isNotBlank()) {
                    folderNamesByHandle[node.handle] = decryptedFolder.name
                }
            }
        }

        val tracks = mutableListOf<TrackEntity>()
        rawNodes.forEach { node ->
            if (node.type != 0) return@forEach
            if (node.encryptedKeyField.isEmpty() || node.encryptedAttr.isEmpty()) return@forEach

            val decrypted = decryptNodeKeyAndName(
                encryptedKeyField = node.encryptedKeyField,
                encryptedAttr = node.encryptedAttr,
                shareKey = link.shareKey,
                preferredOwnerHandles = listOf(link.folderHandle, rootFolderHandle),
                isFile = true
            ) ?: return@forEach

            val fileName = decrypted.name.trim()
            if (fileName.isEmpty() || !FlexibleTrackParser.isSupportedAudioUrl(fileName)) return@forEach
            if (decrypted.rawKey.size != 32) return@forEach

            val folderPath = buildFolderPath(node.parentHandle, rootFolderHandle, parentByHandle, folderNamesByHandle)
            val virtualRelativePath = if (folderPath.isEmpty()) fileName else "$folderPath/$fileName"
            val locator = MegaTrackLocator(
                folderHandle = link.folderHandle,
                fileHandle = node.handle,
                rawFileKey = decrypted.rawKey
            )
            val megaUri = locator.toUriString()

            val parsedMeta = FlexibleTrackParser.buildTrackFromUrl(
                rawUrlOrFilename = virtualRelativePath,
                baseUrl = "https://mega.local",
                index = tracks.size
            ) ?: return@forEach

            val stableId = stableMegaTrackId(link.folderHandle, node.handle)
            val rootName = folderNamesByHandle[rootFolderHandle]?.trim()
            val albumName = if (parsedMeta.album == "Public Cloud Collection") {
                if (!rootName.isNullOrBlank() && !FlexibleTrackParser.isGenericCollectionFolderName(rootName)) {
                    rootName
                } else {
                    "Singles & Loose Tracks"
                }
            } else {
                parsedMeta.album
            }

            tracks.add(
                parsedMeta.copy(
                    id = stableId,
                    album = albumName,
                    streamUrl = megaUri,
                    metadataEnriched = false
                )
            )
        }

        return tracks.sortedWith(compareBy({ it.album.lowercase() }, { it.trackNumber }, { it.title.lowercase() }))
    }

    fun resolveDownloadTarget(
        client: OkHttpClient,
        locator: MegaTrackLocator
    ): MegaDownloadTarget {
        val seq = requestSequence.getAndIncrement()
        val apiUrl = "$MEGA_API_ENDPOINT?id=$seq&n=${locator.folderHandle}"
        val bodyJson = """[{"a":"g","g":1,"n":"${locator.fileHandle}","ssl":2}]"""
        val request = Request.Builder()
            .url(apiUrl)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()

        val rawResponse = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, "resolving MEGA audio link")
            }
            response.body?.string().orEmpty()
        }

        return parseDownloadTargetResponse(rawResponse)
    }

    internal fun parseDownloadTargetResponse(rawResponse: String): MegaDownloadTarget {
        val trimmed = rawResponse.trim()
        if (trimmed.isEmpty()) {
            throw MegaApiException(message = "MEGA returned an empty download link response.")
        }

        val rootElement = runCatching { json.parseToJsonElement(trimmed) }.getOrElse {
            throw MegaApiException(message = "MEGA returned an invalid download link response.")
        }

        extractApiErrorCode(rootElement)?.let { code ->
            throw MegaApiException(errorCode = code, message = mapMegaErrorCode(code))
        }

        val array = rootElement as? JsonArray
            ?: throw MegaApiException(message = "MEGA download response was not a valid list.")
        val firstObj = array.firstOrNull() as? JsonObject
            ?: throw MegaApiException(message = "MEGA download response contained no link.")

        firstObj.intField("e")?.let { err ->
            if (err < 0) {
                throw MegaApiException(errorCode = err, message = mapMegaErrorCode(err))
            }
        }

        val downloadUrl = firstObj.stringField("g")
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            ?: throw MegaApiException(message = "MEGA did not provide a playable download URL for this file.")
        val sizeBytes = firstObj.longField("s") ?: -1L
        return MegaDownloadTarget(url = downloadUrl, sizeBytes = sizeBytes)
    }

    fun wrapDecryptingStream(input: InputStream, locator: MegaTrackLocator): InputStream =
        MegaCtrDecryptingInputStream(
            source = input,
            rawFileKey = locator.rawFileKey,
            startBlockIndex = 0L,
            skipInBlock = 0
        )

    /**
     * Fetches and decrypts a bounded byte slice from a MEGA file using HTTP Range requests
     * and an exact AES-128-CTR block counter offset (reads at most ~length+16 bytes).
     */
    fun readRangeDecrypted(
        client: OkHttpClient,
        downloadUrl: String,
        locator: MegaTrackLocator,
        startOffset: Long,
        length: Int
    ): ByteArray {
        if (length <= 0 || startOffset < 0L) return ByteArray(0)
        val blockIndex = startOffset / 16L
        val alignedStart = blockIndex * 16L
        val skipInBlock = (startOffset - alignedStart).toInt()
        val totalToRead = skipInBlock + length
        val alignedEnd = alignedStart + totalToRead - 1L

        val request = Request.Builder()
            .url(downloadUrl)
            .get()
            .header("Range", "bytes=$alignedStart-$alignedEnd")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, "reading audio header tags")
            }
            val body = response.body ?: return ByteArray(0)
            val buffer = ByteArray(totalToRead)
            var bytesRead = 0
            body.byteStream().use { input ->
                // If the server returned 200 OK instead of 206, skip up to alignedStart safely
                val skipTarget = if (response.code == 200 && alignedStart > 0L) alignedStart else 0L
                if (skipTarget > 0L) {
                    var remaining = skipTarget
                    val sink = ByteArray(8192)
                    while (remaining > 0L) {
                        val n = input.read(sink, 0, minOf(sink.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        remaining -= n
                    }
                    if (remaining > 0L) return ByteArray(0)
                }
                while (bytesRead < totalToRead) {
                    val n = input.read(buffer, bytesRead, totalToRead - bytesRead)
                    if (n <= 0) break
                    bytesRead += n
                }
            }
            if (bytesRead <= skipInBlock) return ByteArray(0)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            val iv = deriveFileCtrIvForBlock(locator.rawFileKey, blockIndex)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(locator.aesKey, "AES"), IvParameterSpec(iv))
            val decrypted = cipher.doFinal(buffer, 0, bytesRead)
            return decrypted.copyOfRange(skipInBlock, decrypted.size)
        }
    }

    internal fun deriveFileAesKey(rawFileKey: ByteArray): ByteArray {
        require(rawFileKey.size == 32) { "MEGA file key must be 32 bytes." }
        val key = ByteArray(16)
        for (i in 0 until 16) {
            key[i] = (rawFileKey[i].toInt() xor rawFileKey[i + 16].toInt()).toByte()
        }
        return key
    }

    internal fun deriveFileCtrIv(rawFileKey: ByteArray): ByteArray =
        deriveFileCtrIvForBlock(rawFileKey, 0L)

    internal fun deriveFileCtrIvForBlock(rawFileKey: ByteArray, blockIndex: Long): ByteArray {
        require(rawFileKey.size == 32) { "MEGA file key must be 32 bytes." }
        val iv = ByteArray(16)
        System.arraycopy(rawFileKey, 16, iv, 0, 8)
        var counter = blockIndex
        for (i in 15 downTo 8) {
            iv[i] = (counter and 0xFFL).toByte()
            counter = counter ushr 8
        }
        return iv
    }

    internal fun decryptNodeKeyEcb(encryptedKey: ByteArray, shareKey: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(shareKey, "AES"))
        return cipher.doFinal(encryptedKey)
    }

    internal fun decryptAttributesCbc(encryptedAttr: ByteArray, aesKey: ByteArray): String? {
        if (encryptedAttr.isEmpty() || encryptedAttr.size % 16 != 0) return null
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(ByteArray(16)))
        val decrypted = cipher.doFinal(encryptedAttr)
        val text = String(decrypted, Charsets.UTF_8).trimEnd('\u0000')
        if (!text.startsWith("MEGA{")) return null
        return text.removePrefix("MEGA")
    }

    private data class DecryptedNode(
        val rawKey: ByteArray,
        val name: String
    )

    private fun decryptNodeKeyAndName(
        encryptedKeyField: String,
        encryptedAttr: String,
        shareKey: ByteArray,
        preferredOwnerHandles: List<String>,
        isFile: Boolean
    ): DecryptedNode? {
        val attrBytes = runCatching { base64UrlDecode(encryptedAttr) }.getOrNull() ?: return null
        val entries = encryptedKeyField.split('/').mapNotNull { segment ->
            val colonIdx = segment.indexOf(':')
            if (colonIdx <= 0 || colonIdx == segment.lastIndex) return@mapNotNull null
            segment.substring(0, colonIdx) to segment.substring(colonIdx + 1)
        }
        if (entries.isEmpty()) return null

        val orderedEntries = entries.sortedBy { (owner, _) ->
            val idx = preferredOwnerHandles.indexOf(owner)
            if (idx >= 0) idx else Int.MAX_VALUE
        }

        for ((_, b64Key) in orderedEntries) {
            val encKeyBytes = runCatching { base64UrlDecode(b64Key) }.getOrNull() ?: continue
            if (encKeyBytes.size != 16 && encKeyBytes.size != 32) continue
            if (isFile && encKeyBytes.size != 32) continue

            val rawNodeKey = runCatching { decryptNodeKeyEcb(encKeyBytes, shareKey) }.getOrNull() ?: continue
            val attrAesKey = if (rawNodeKey.size == 32) deriveFileAesKey(rawNodeKey) else rawNodeKey
            val jsonStr = runCatching { decryptAttributesCbc(attrBytes, attrAesKey) }.getOrNull() ?: continue
            val attrObj = runCatching { json.parseToJsonElement(jsonStr) as? JsonObject }.getOrNull() ?: continue
            val name = attrObj.stringField("n") ?: continue
            return DecryptedNode(rawKey = rawNodeKey, name = name)
        }
        return null
    }

    private fun buildFolderPath(
        parentHandle: String,
        rootFolderHandle: String,
        parentByHandle: Map<String, String>,
        folderNamesByHandle: Map<String, String>
    ): String {
        val segments = ArrayDeque<String>()
        var current = parentHandle
        val visited = HashSet<String>()
        while (current.isNotEmpty() && current != rootFolderHandle && visited.add(current)) {
            val name = folderNamesByHandle[current]
            if (!name.isNullOrBlank()) {
                segments.addFirst(name)
            }
            current = parentByHandle[current].orEmpty()
        }
        return segments.joinToString("/")
    }

    private fun stableMegaTrackId(folderHandle: String, fileHandle: String): String {
        val raw = "mega:$folderHandle:$fileHandle"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return "trk_" + digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun extractApiErrorCode(element: JsonElement): Int? {
        return when (element) {
            is JsonPrimitive -> element.intOrNull?.takeIf { it < 0 }
            is JsonArray -> (element.firstOrNull() as? JsonPrimitive)?.intOrNull?.takeIf { it < 0 }
            else -> null
        }
    }

    fun mapHttpError(httpCode: Int, context: String): MegaApiException {
        val msg = when (httpCode) {
            509 -> "MEGA transfer quota exceeded. Please try again later."
            403 -> "MEGA denied access while $context (HTTP 403)."
            404, 410 -> "MEGA file or folder was not found (HTTP $httpCode)."
            429 -> "MEGA rate limit reached. Please wait a moment and try again."
            else -> "MEGA server returned HTTP $httpCode while $context."
        }
        return MegaApiException(httpCode = httpCode, message = msg)
    }

    fun mapMegaErrorCode(code: Int): String = when (code) {
        -1, -3, -4 -> "MEGA is temporarily busy or rate-limiting requests. Please try again shortly."
        -9 -> "MEGA folder or audio file could not be found (it may have been moved or removed)."
        -11, -12, -13, -14 -> "Access to this MEGA file or folder was denied."
        -16 -> "This MEGA link has been blocked or disabled."
        -17 -> "MEGA transfer quota exceeded. Please try again later."
        -18 -> "This MEGA file is temporarily unavailable. Please try again shortly."
        else -> "MEGA API error ($code). Please verify the shared folder link and try again."
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intField(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.longField(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    // Pure-Kotlin RFC 4648 Base64URL encode/decode (minSdk 24 & pure JVM test safe)
    private const val B64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun base64UrlEncode(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder((input.size * 4 + 2) / 3)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val hasB1 = i + 1 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
            val hasB2 = i + 2 < input.size
            val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(B64URL_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(B64URL_ALPHABET[(triple ushr 12) and 0x3F])
            if (hasB1) out.append(B64URL_ALPHABET[(triple ushr 6) and 0x3F])
            if (hasB2) out.append(B64URL_ALPHABET[triple and 0x3F])
            i += 3
        }
        return out.toString()
    }

    fun base64UrlDecode(input: String): ByteArray {
        val clean = input.trim().trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        val out = ByteArray((clean.length * 3) / 4)
        var outIdx = 0
        var i = 0
        while (i < clean.length) {
            val c0 = base64CharValue(clean[i])
            val c1 = if (i + 1 < clean.length) base64CharValue(clean[i + 1]) else throw IllegalArgumentException("Invalid Base64URL length")
            val c2 = if (i + 2 < clean.length) base64CharValue(clean[i + 2]) else -1
            val c3 = if (i + 3 < clean.length) base64CharValue(clean[i + 3]) else -1

            out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (c2 >= 0) {
                out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            }
            if (c3 >= 0) {
                out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
            i += 4
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    private fun base64CharValue(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '-', '+' -> 62
        '_', '/' -> 63
        else -> throw IllegalArgumentException("Invalid Base64URL character: $c")
    }
}
