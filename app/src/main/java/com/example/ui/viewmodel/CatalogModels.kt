package com.example.ui.viewmodel

import com.example.data.model.TrackEntity

data class AlbumGroup(
    val name: String,
    val artist: String,
    val artUrl: String?,
    val tracks: List<TrackEntity>,
    val hasHiRes: Boolean
)

data class ArtistGroup(
    val name: String,
    val trackCount: Int,
    val albumCount: Int,
    val artUrl: String?,
    val tracks: List<TrackEntity>
)

private fun isFallbackAlbumName(name: String): Boolean {
    val norm = name.trim().lowercase()
    return norm == "singles & loose tracks" ||
        norm == "public cloud collection" ||
        norm == "mega cloud collection" ||
        norm == "unknown album" ||
        norm.isEmpty()
}

private fun isFallbackArtistName(name: String): Boolean {
    val norm = name.trim().lowercase()
    return norm == "unknown artist" || norm.isEmpty()
}

fun List<TrackEntity>.groupIntoAlbums(): List<AlbumGroup> {
    return groupBy { it.album.trim().ifBlank { "Singles & Loose Tracks" } }
        .map { (albumName, albumTracks) ->
            val distinctNamedArtists = albumTracks
                .map { it.artist.trim() }
                .filterNot { isFallbackArtistName(it) }
                .distinctBy { it.lowercase() }
            val displayArtist = when {
                distinctNamedArtists.size > 1 -> "Various Artists"
                distinctNamedArtists.size == 1 -> distinctNamedArtists.first()
                else -> "Unknown Artist"
            }
            AlbumGroup(
                name = albumName,
                artist = displayArtist,
                artUrl = albumTracks.firstOrNull { !it.albumArtUrl.isNullOrBlank() }?.albumArtUrl,
                tracks = albumTracks.sortedWith(compareBy({ it.trackNumber }, { it.title.lowercase() })),
                hasHiRes = albumTracks.any { it.isHiRes }
            )
        }
        .sortedWith(
            compareBy<AlbumGroup> { if (isFallbackAlbumName(it.name)) 1 else 0 }
                .thenBy { it.name.lowercase() }
        )
}

fun List<TrackEntity>.groupIntoArtists(): List<ArtistGroup> {
    return groupBy { it.artist.trim().ifBlank { "Unknown Artist" } }
        .map { (artistName, artistTracks) ->
            ArtistGroup(
                name = artistName,
                trackCount = artistTracks.size,
                albumCount = artistTracks
                    .map { it.album.trim().ifBlank { "Singles & Loose Tracks" } }
                    .distinctBy { it.lowercase() }
                    .size,
                artUrl = artistTracks.firstOrNull { !it.albumArtUrl.isNullOrBlank() }?.albumArtUrl,
                tracks = artistTracks.sortedWith(compareBy({ it.album.lowercase() }, { it.trackNumber }, { it.title.lowercase() }))
            )
        }
        .sortedWith(
            compareBy<ArtistGroup> { if (isFallbackArtistName(it.name)) 1 else 0 }
                .thenBy { it.name.lowercase() }
        )
}
