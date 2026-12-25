package com.example.data.remote

import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

class MegaDownloadUrlCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CachedEntry(
        val target: MegaDownloadTarget,
        val expiresAtMs: Long
    )

    private val entries = ConcurrentHashMap<String, CachedEntry>()

    fun get(locator: MegaTrackLocator): MegaDownloadTarget? {
        val key = keyOf(locator)
        val entry = entries[key] ?: return null
        if (clockMs() >= entry.expiresAtMs) {
            entries.remove(key, entry)
            return null
        }
        return entry.target
    }

    fun put(locator: MegaTrackLocator, target: MegaDownloadTarget) {
        entries[keyOf(locator)] = CachedEntry(
            target = target,
            expiresAtMs = clockMs() + ttlMs
        )
    }

    fun invalidate(locator: MegaTrackLocator) {
        entries.remove(keyOf(locator))
    }

    fun resolve(
        client: OkHttpClient,
        locator: MegaTrackLocator,
        forceRefresh: Boolean = false
    ): MegaDownloadTarget {
        if (!forceRefresh) {
            get(locator)?.let { return it }
        }
        val fresh = MegaCloudClient.resolveDownloadTarget(client, locator)
        put(locator, fresh)
        return fresh
    }

    fun clear() {
        entries.clear()
    }

    private fun keyOf(locator: MegaTrackLocator): String =
        "${locator.folderHandle}:${locator.fileHandle}"

    companion object {
        const val DEFAULT_TTL_MS: Long = 20L * 60L * 1000L
    }
}
