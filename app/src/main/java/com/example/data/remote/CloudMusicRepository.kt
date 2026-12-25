package com.example.data.remote

import android.content.Context
import com.example.data.local.PlaylistDao
import com.example.data.local.TrackDao
import com.example.data.model.PlaylistEntity
import com.example.data.model.PlaylistTrackCrossRef
import com.example.data.model.PlaylistWithTracks
import com.example.data.model.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

sealed class SyncResult {
    data class Success(val trackCount: Int) : SyncResult()
    data class Failure(val message: String) : SyncResult()
    data object NotConfigured : SyncResult()
}

data class MetadataScanState(
    val isScanning: Boolean = false,
    val scannedCount: Int = 0,
    val totalCount: Int = 0,
    val statusMessage: String? = null
)

class CloudMusicRepository(
    context: Context,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val okHttpClient: OkHttpClient
) {

    private val metadataExtractor = EmbeddedMetadataExtractor(context)
    private val enrichmentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var enrichmentJob: Job? = null
    private var megaScanJob: Job? = null
    private val _metadataScanState = MutableStateFlow(MetadataScanState())
    val metadataScanState: StateFlow<MetadataScanState> = _metadataScanState.asStateFlow()

    val isServerConfigured: Boolean
        get() = AdminServerConfig.isConfigured

    fun observeAllTracks(): Flow<List<TrackEntity>> = trackDao.observeAllTracks()

    fun observeLikedTracks(): Flow<List<TrackEntity>> = trackDao.observeLikedTracks()

    fun observeRecentlyPlayed(limit: Int = 20): Flow<List<TrackEntity>> =
        trackDao.observeRecentlyPlayed(limit)

    fun observePlaylistsWithTracks(): Flow<List<PlaylistWithTracks>> = combine(
        playlistDao.observePlaylists(),
        playlistDao.observeAllPlaylistTrackRefs(),
        trackDao.observeAllTracks()
    ) { playlists, refs, tracks ->
        val trackMap = tracks.associateBy { it.id }
        val refsByPlaylist = refs.groupBy { it.playlistId }
        playlists.map { playlist ->
            val playlistTracks = refsByPlaylist[playlist.id]
                ?.mapNotNull { trackMap[it.trackId] }
                ?: emptyList()
            PlaylistWithTracks(playlist = playlist, tracks = playlistTracks)
        }
    }

    suspend fun syncCatalog(): SyncResult = withContext(Dispatchers.IO) {
        if (!AdminServerConfig.isConfigured) {
            return@withContext SyncResult.NotConfigured
        }

        // 0. If configured base URL is a MEGA public folder, purge non-MEGA legacy rows and sync
        if (MegaCloudClient.isMegaFolderUrl(AdminServerConfig.baseUrl)) {
            trackDao.deleteTracksNotMatchingStreamUrlPattern("${MegaCloudClient.MEGA_URI_PREFIX}%")
            playlistDao.deleteOrphanedPlaylistRefs()
            return@withContext syncFromMegaFolder(AdminServerConfig.baseUrl)
        }

        val validationErrors = mutableListOf<String>()
        var lastNetworkError: Exception? = null
        var lastHttpCode: Int? = null

        // 1. Validate explicit direct audio filenames/URLs first if configured
        val directTracks = AdminServerConfig.directTrackEntries
            .filter { FlexibleTrackParser.isSupportedAudioUrl(it) }
            .mapIndexedNotNull { idx, entry ->
                FlexibleTrackParser.buildTrackFromUrl(
                    rawUrlOrFilename = entry,
                    baseUrl = AdminServerConfig.baseUrl,
                    index = idx
                )
            }.distinctBy { it.streamUrl }

        if (directTracks.isNotEmpty()) {
            val validatedDirect = validateStreamUrls(directTracks, validationErrors)
            if (validatedDirect.isNotEmpty()) {
                trackDao.replaceCatalogPreservingUserState(validatedDirect)
                playlistDao.deleteOrphanedPlaylistRefs()
                scheduleBackgroundEnrichment()
                return@withContext SyncResult.Success(validatedDirect.size)
            }
        }

        // 2. Check configured endpoint or probe structured manifests before HTML page scraping
        val candidateEndpoints = buildCandidateCatalogUrls()
        var htmlFallbackTracks: List<TrackEntity> = emptyList()

        for (candidate in candidateEndpoints) {
            try {
                val result = fetchTracksFromCandidateUrl(
                    url = candidate.url,
                    allowHtmlFallback = candidate.allowHtmlFallback
                )
                if (result.tracks.isEmpty()) continue

                if (result.fromHtml) {
                    if (htmlFallbackTracks.isEmpty()) {
                        htmlFallbackTracks = result.tracks
                    }
                    continue
                }

                val validated = validateStreamUrls(result.tracks, validationErrors)
                if (validated.isNotEmpty()) {
                    trackDao.replaceCatalogPreservingUserState(validated)
                    scheduleBackgroundEnrichment()
                    return@withContext SyncResult.Success(validated.size)
                }
            } catch (e: HttpStatusException) {
                lastHttpCode = e.code
            } catch (e: Exception) {
                lastNetworkError = e
            }
        }

        // 3. Fall back to validating HTML-discovered tracks only if no structured manifest succeeded
        if (htmlFallbackTracks.isNotEmpty()) {
            val validatedHtml = validateStreamUrls(htmlFallbackTracks, validationErrors)
            if (validatedHtml.isNotEmpty()) {
                trackDao.replaceCatalogPreservingUserState(validatedHtml)
                playlistDao.deleteOrphanedPlaylistRefs()
                scheduleBackgroundEnrichment()
                return@withContext SyncResult.Success(validatedHtml.size)
            }
        }

        if (validationErrors.isNotEmpty()) {
            return@withContext SyncResult.Failure(formatValidationFailure(validationErrors))
        }

        if (lastNetworkError != null) {
            return@withContext SyncResult.Failure(formatNetworkError(lastNetworkError))
        }

        val failureMessage = when (lastHttpCode) {
            401, 403 -> "Stream catalog access denied ($lastHttpCode)."
            else -> "No playable audio catalog was found at ${AdminServerConfig.baseUrl}. Host a catalog.json / tracks.txt manifest or direct audio links."
        }
        SyncResult.Failure(failureMessage)
    }

    private suspend fun syncFromMegaFolder(folderUrl: String): SyncResult {
        return try {
            val megaTracks = MegaCloudClient.fetchFolderTracks(okHttpClient, folderUrl)
            if (megaTracks.isEmpty()) {
                return SyncResult.Failure("No supported audio files were found in the shared MEGA folder.")
            }
            trackDao.replaceCatalogPreservingUserState(megaTracks)
            playlistDao.deleteOrphanedPlaylistRefs()
            SyncResult.Success(megaTracks.size)
        } catch (e: MegaApiException) {
            SyncResult.Failure(e.message ?: "Unable to load MEGA shared folder.")
        } catch (e: Exception) {
            SyncResult.Failure(formatNetworkError(e))
        }
    }

    private suspend fun validateStreamUrls(
        tracks: List<TrackEntity>,
        validationErrors: MutableList<String>
    ): List<TrackEntity> = coroutineScope {
        val semaphore = Semaphore(4)
        tracks.map { track ->
            async {
                if (MegaCloudClient.isMegaTrackUri(track.streamUrl)) {
                    return@async track
                }
                semaphore.withPermit {
                    when (val result = StreamUrlResolver.verifyOrResolveAudioUrl(okHttpClient, track.streamUrl)) {
                        is StreamCheckResult.Playable -> {
                            if (result.resolvedUrl != track.streamUrl) {
                                track.copy(streamUrl = result.resolvedUrl)
                            } else {
                                track
                            }
                        }
                        is StreamCheckResult.Invalid -> {
                            synchronized(validationErrors) {
                                validationErrors.add(result.reason)
                            }
                            null
                        }
                        is StreamCheckResult.TransientNetworkError -> track
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private data class CandidateEndpoint(
        val url: String,
        val allowHtmlFallback: Boolean
    )

    private data class CandidateFetchResult(
        val tracks: List<TrackEntity>,
        val fromHtml: Boolean
    )

    private fun buildCandidateCatalogUrls(): List<CandidateEndpoint> {
        val base = AdminServerConfig.baseUrl
        val candidates = mutableListOf<CandidateEndpoint>()

        fun addCandidate(url: String?, allowHtmlFallback: Boolean) {
            val clean = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
            if (candidates.none { it.url == clean }) {
                candidates.add(CandidateEndpoint(url = clean, allowHtmlFallback = allowHtmlFallback))
            }
        }

        // Folder / public-share URLs placed in AUDIO_SERVER_DIRECT_TRACKS
        AdminServerConfig.directTrackEntries
            .filterNot { FlexibleTrackParser.isSupportedAudioUrl(it) }
            .forEach { entry ->
                addCandidate(FlexibleTrackParser.resolveUrl(base, entry), allowHtmlFallback = true)
            }

        addCandidate(AdminServerConfig.resolvedCatalogUrl, allowHtmlFallback = true)
        addCandidate(base, allowHtmlFallback = true)

        val manifestNames = listOf(
            "catalog.json",
            "tracks.json",
            "index.json",
            "tracks.txt",
            "playlist.m3u",
            "playlist.m3u8"
        )
        manifestNames.forEach { name ->
            addCandidate(FlexibleTrackParser.resolveUrl(base, name), allowHtmlFallback = false)
        }
        return candidates
    }

    private fun fetchTracksFromCandidateUrl(
        url: String,
        allowHtmlFallback: Boolean
    ): CandidateFetchResult {
        // Check if the configured URL itself is a direct audio stream URL
        if (FlexibleTrackParser.isSupportedAudioUrl(url)) {
            val single = listOfNotNull(
                FlexibleTrackParser.buildTrackFromUrl(url, AdminServerConfig.baseUrl, 0)
            )
            return CandidateFetchResult(tracks = single, fromHtml = false)
        }

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json, text/plain, audio/x-mpegurl, text/html, */*")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code)
            }
            val effectiveUrl = response.request.url.toString()
            val contentType = response.header("Content-Type").orEmpty()
            if (StreamUrlResolver.isAudioMimeType(contentType)) {
                val single = listOfNotNull(
                    FlexibleTrackParser.buildTrackFromUrl(effectiveUrl, AdminServerConfig.baseUrl, 0)
                )
                return CandidateFetchResult(tracks = single, fromHtml = false)
            }
            val body = response.body?.string().orEmpty()
            val parsed = FlexibleTrackParser.parseCatalogPayload(
                rawPayload = body,
                contentType = contentType,
                baseUrl = effectiveUrl,
                allowHtmlFallback = allowHtmlFallback
            )
            val isHtmlResponse = contentType.contains("html", ignoreCase = true) ||
                body.trimStart().startsWith("<!doctype", ignoreCase = true) ||
                body.trimStart().startsWith("<html", ignoreCase = true)
            return CandidateFetchResult(tracks = parsed, fromHtml = isHtmlResponse)
        }
    }

    private fun formatValidationFailure(errors: List<String>): String {
        val first = errors.firstOrNull().orEmpty()
        return when {
            first.contains("text/html", ignoreCase = true) ||
                first.contains("HTML/text", ignoreCase = true) ->
                "The streaming URL opened a web share page rather than direct audio files. Host a catalog.json / tracks.txt manifest or direct audio links."
            first.contains("Access denied", ignoreCase = true) ->
                "Access to the streaming audio files was denied by the server."
            first.contains("not found", ignoreCase = true) ->
                "The listed audio files could not be found on the streaming server."
            first.isNotBlank() -> first
            else -> "No playable audio streams were found at ${AdminServerConfig.baseUrl}."
        }
    }

    private fun scheduleBackgroundEnrichment() {
        enrichmentJob?.cancel()
        enrichmentJob = enrichmentScope.launch {
            val pending = trackDao.getUnenrichedTracksOnce()
                .filterNot { MegaCloudClient.isMegaTrackUri(it.streamUrl) }
            if (pending.isEmpty()) return@launch
            val semaphore = Semaphore(1)
            coroutineScope {
                pending.map { track ->
                    async {
                        semaphore.withPermit {
                            val prevPriority = runCatching {
                                val p = android.os.Process.getThreadPriority(android.os.Process.myTid())
                                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                                p
                            }.getOrNull()
                            val enriched = try {
                                metadataExtractor.extractFromStream(track)
                            } finally {
                                if (prevPriority != null) {
                                    runCatching { android.os.Process.setThreadPriority(prevPriority) }
                                }
                            }
                            if (enriched != null) {
                                trackDao.updateEnrichedMetadata(
                                    trackId = track.id,
                                    title = enriched.title,
                                    artist = enriched.artist,
                                    album = enriched.album,
                                    genre = enriched.genre,
                                    albumArtUrl = enriched.albumArtUrl,
                                    durationMs = enriched.durationMs,
                                    sampleRateHz = enriched.sampleRateHz,
                                    bitDepth = enriched.bitDepth,
                                    bitrateKbps = enriched.bitrateKbps,
                                    trackNumber = enriched.trackNumber
                                )
                            } else {
                                trackDao.updateEnrichedMetadata(
                                    trackId = track.id,
                                    title = null,
                                    artist = null,
                                    album = null,
                                    genre = null,
                                    albumArtUrl = null,
                                    durationMs = 0L,
                                    sampleRateHz = 0,
                                    bitDepth = 0,
                                    bitrateKbps = 0,
                                    trackNumber = 0
                                )
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }

    fun startLazyMegaMetadataScan() {
        if (megaScanJob?.isActive == true) return
        megaScanJob = enrichmentScope.launch {
            val pending = trackDao.getAllTracksOnce().filter { track ->
                MegaCloudClient.isMegaTrackUri(track.streamUrl) && (
                    !track.metadataEnriched ||
                        track.artist.equals("Unknown Artist", ignoreCase = true) ||
                        track.album.equals("Singles & Loose Tracks", ignoreCase = true) ||
                        track.album.equals("Public Cloud Collection", ignoreCase = true) ||
                        track.album.equals("MEGA Cloud Collection", ignoreCase = true)
                    )
            }
            if (pending.isEmpty()) {
                _metadataScanState.value = MetadataScanState()
                return@launch
            }

            val completed = AtomicInteger(0)
            val aborted = AtomicBoolean(false)
            _metadataScanState.value = MetadataScanState(
                isScanning = true,
                scannedCount = 0,
                totalCount = pending.size,
                statusMessage = null
            )

            val semaphore = Semaphore(2)
            try {
                coroutineScope {
                    pending.map { track ->
                        async {
                            if (aborted.get()) return@async
                            semaphore.withPermit {
                                if (aborted.get()) return@withPermit
                                val prevPriority = runCatching {
                                    val p = android.os.Process.getThreadPriority(android.os.Process.myTid())
                                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                                    p
                                }.getOrNull()
                                try {
                                    val locator = MegaCloudClient.parseTrackLocator(track.streamUrl)
                                    if (locator != null) {
                                        val target = MegaCloudClient.resolveDownloadTarget(okHttpClient, locator)
                                        val prefixLength = if (target.sizeBytes in 1L..262144L) {
                                            target.sizeBytes.toInt()
                                        } else {
                                            262144
                                        }
                                        val prefixBytes = MegaCloudClient.readRangeDecrypted(
                                            client = okHttpClient,
                                            downloadUrl = target.url,
                                            locator = locator,
                                            startOffset = 0L,
                                            length = prefixLength
                                        )
                                        var tags = AudioHeaderTagReader.parsePrefix(prefixBytes)
                                        // Fall back to ID3v1 tail tags for MP3s without complete prefix tags
                                        if ((tags == null || !tags.hasBasicInfo) &&
                                            target.sizeBytes > 128L &&
                                            track.format.equals("MP3", ignoreCase = true)
                                        ) {
                                            val tailBytes = MegaCloudClient.readRangeDecrypted(
                                                client = okHttpClient,
                                                downloadUrl = target.url,
                                                locator = locator,
                                                startOffset = target.sizeBytes - 128L,
                                                length = 128
                                            )
                                            tags = AudioHeaderTagReader.mergeTags(
                                                primary = tags,
                                                fallback = AudioHeaderTagReader.parseId3v1(tailBytes)
                                            )
                                        }

                                        val cachedArtUri = if (track.albumArtUrl.isNullOrBlank()) {
                                            tags?.embeddedArtworkBytes?.let { bytes ->
                                                metadataExtractor.saveArtworkBytes(track.id, bytes)
                                            }
                                        } else {
                                            null
                                        }

                                        trackDao.updateEnrichedMetadata(
                                            trackId = track.id,
                                            title = tags?.title?.takeIf { it.isNotBlank() },
                                            artist = tags?.artist?.takeIf { it.isNotBlank() },
                                            album = tags?.album?.takeIf { it.isNotBlank() },
                                            genre = tags?.genre?.takeIf { it.isNotBlank() },
                                            albumArtUrl = cachedArtUri,
                                            durationMs = 0L,
                                            sampleRateHz = tags?.sampleRateHz ?: 0,
                                            bitDepth = tags?.bitDepth ?: 0,
                                            bitrateKbps = 0,
                                            trackNumber = tags?.trackNumber ?: 0
                                        )
                                    }
                                    delay(120L)
                                } catch (e: MegaApiException) {
                                    if (e.httpCode == 509 || e.httpCode == 429 ||
                                        e.errorCode == -17 || e.errorCode == -4 || e.errorCode == -3
                                    ) {
                                        aborted.set(true)
                                        _metadataScanState.value = MetadataScanState(
                                            isScanning = false,
                                            scannedCount = completed.get(),
                                            totalCount = pending.size,
                                            statusMessage = "Tag scan paused due to MEGA rate limit."
                                        )
                                    }
                                } catch (_: Exception) {
                                    // Skip unreachable individual track without stalling the batch
                                } finally {
                                    if (prevPriority != null) {
                                        runCatching { android.os.Process.setThreadPriority(prevPriority) }
                                    }
                                    if (!aborted.get()) {
                                        val done = completed.incrementAndGet()
                                        _metadataScanState.value = MetadataScanState(
                                            isScanning = done < pending.size,
                                            scannedCount = done,
                                            totalCount = pending.size
                                        )
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                if (!aborted.get()) {
                    _metadataScanState.value = MetadataScanState(isScanning = false)
                }
            }
        }
    }

    fun enrichTrackFromLocalFileAsync(track: TrackEntity, localUri: String) {
        enrichmentScope.launch {
            val localFile = runCatching { File(java.net.URI(localUri)) }.getOrNull() ?: return@launch
            if (!localFile.exists() || localFile.length() == 0L) return@launch
            val existing = trackDao.getTrackById(track.id) ?: return@launch
            val needsMoreMeta = !existing.metadataEnriched ||
                existing.albumArtUrl.isNullOrBlank() ||
                existing.artist.equals("Unknown Artist", ignoreCase = true) ||
                existing.album.equals("Singles & Loose Tracks", ignoreCase = true) ||
                existing.album.equals("Public Cloud Collection", ignoreCase = true) ||
                existing.durationMs <= 0L
            if (!needsMoreMeta) return@launch
            val enriched = metadataExtractor.extractFromLocalFile(existing, localFile) ?: return@launch
            trackDao.updateEnrichedMetadata(
                trackId = existing.id,
                title = enriched.title,
                artist = enriched.artist,
                album = enriched.album,
                genre = enriched.genre,
                albumArtUrl = enriched.albumArtUrl,
                durationMs = enriched.durationMs,
                sampleRateHz = enriched.sampleRateHz,
                bitDepth = enriched.bitDepth,
                bitrateKbps = enriched.bitrateKbps,
                trackNumber = enriched.trackNumber
            )
        }
    }

    suspend fun enrichTrackFromPlayback(
        trackId: String,
        title: String?,
        artist: String?,
        album: String?,
        genre: String?,
        artworkBytes: ByteArray?,
        sampleRateHz: Int = 0,
        bitDepth: Int = 0,
        bitrateKbps: Int = 0
    ) = withContext(Dispatchers.IO) {
        if (trackId.isBlank()) return@withContext
        val existing = trackDao.getTrackById(trackId) ?: return@withContext
        val cachedArtUri = if (existing.albumArtUrl.isNullOrBlank() && artworkBytes != null) {
            metadataExtractor.saveArtworkBytes(trackId, artworkBytes)
        } else {
            null
        }
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() && it != existing.title }
        val cleanArtist = artist?.trim()?.takeIf { it.isNotEmpty() && it != existing.artist }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() && it != existing.album }
        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() && it != existing.genre }
        val newSampleRate = if (sampleRateHz > 0 && sampleRateHz != existing.sampleRateHz) sampleRateHz else 0
        val newBitDepth = if (bitDepth > 0 && bitDepth != existing.bitDepth) bitDepth else 0
        val newBitrate = if (bitrateKbps > 0 && bitrateKbps != existing.bitrateKbps) bitrateKbps else 0

        if (cleanTitle != null || cleanArtist != null || cleanAlbum != null ||
            cleanGenre != null || cachedArtUri != null || newSampleRate > 0 || newBitDepth > 0 || newBitrate > 0
        ) {
            trackDao.updateEnrichedMetadata(
                trackId = trackId,
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                genre = cleanGenre,
                albumArtUrl = cachedArtUri,
                durationMs = 0L,
                sampleRateHz = newSampleRate,
                bitDepth = newBitDepth,
                bitrateKbps = newBitrate,
                trackNumber = 0
            )
        }
    }

    suspend fun toggleLike(track: TrackEntity) {
        val nextLiked = !track.isLiked
        val likedAt = if (nextLiked) System.currentTimeMillis() else 0L
        trackDao.setLiked(track.id, nextLiked, likedAt)
    }

    suspend fun recordTrackPlayed(trackId: String) {
        trackDao.updateLastPlayed(trackId, System.currentTimeMillis())
    }

    suspend fun createPlaylist(name: String, initialTrackId: String? = null): PlaylistEntity {
        val playlist = PlaylistEntity(name = name.trim())
        playlistDao.insertPlaylist(playlist)
        if (!initialTrackId.isNullOrBlank()) {
            playlistDao.addTrackToPlaylist(
                PlaylistTrackCrossRef(playlistId = playlist.id, trackId = initialTrackId)
            )
        }
        return playlist
    }

    suspend fun renamePlaylist(playlistId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            playlistDao.renamePlaylist(playlistId, trimmed)
        }
    }

    suspend fun deletePlaylist(playlistId: String) {
        playlistDao.deletePlaylist(playlistId)
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String) {
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId))
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
    }

    private fun formatNetworkError(e: Exception): String = when (e) {
        is UnknownHostException -> "Unable to reach streaming server. Check your internet connection."
        is SocketTimeoutException -> "Streaming server timed out. Please try again."
        is SSLException -> "Secure connection to streaming server failed."
        is IOException -> "Network error while loading music catalog."
        else -> "Unable to load music catalog."
    }

    private class HttpStatusException(val code: Int) : RuntimeException("HTTP $code")
}
