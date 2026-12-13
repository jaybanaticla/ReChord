package com.music.bitchord.tidal

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The official TIDAL API (openapi.tidal.com/v2, JSON:API) for catalogue and user data.
 * Every call carries the signed-in user's token from the official Auth SDK. Metadata only:
 * nothing here fetches or resolves audio.
 */
class TidalApi(
    private val token: suspend () -> String?,
    private val baseUrl: String = BASE_URL,
    private val countryCode: () -> String = { Locale.getDefault().country.ifBlank { "US" } },
) {
    suspend fun searchTracks(query: String, cursor: String? = null): TidalPage<TidalTrack> =
        enrich(search(query, "tracks", cursor, TidalJson::tracks))

    suspend fun searchAlbums(query: String, cursor: String? = null): TidalPage<TidalAlbum> =
        albumArt(search(query, "albums", cursor, TidalJson::albums))

    /**
     * The search id is opaque now: the first page comes from /searchResults?filter[query]=,
     * later pages from /searchResults/{id}/relationships/{rel}. The returned cursor carries
     * both ("id cursor") so callers keep passing one string.
     */
    private suspend fun <T> search(query: String, rel: String, cursor: String?, parse: (String) -> TidalPage<T>): TidalPage<T> {
        if (cursor != null) {
            val id = cursor.substringBefore(' ')
            val c = cursor.substringAfter(' ', "")
            val page = parse(get(TidalPaths.searchPage(id, rel, countryCode(), c)))
            return page.copy(nextCursor = page.nextCursor?.let { id + " " + it })
        }
        val (id, doc) = TidalJson.searchRelationship(get(TidalPaths.search(query, rel, countryCode())), rel)
        val page = parse(doc)
        return page.copy(nextCursor = if (id != null) page.nextCursor?.let { id + " " + it } else null)
    }

    suspend fun favoriteTracks(cursor: String? = null): TidalPage<TidalTrack> =
        enrich(TidalJson.tracks(get(TidalPaths.favoriteTracks(countryCode(), cursor))))

    suspend fun favoriteAlbums(cursor: String? = null): TidalPage<TidalAlbum> =
        albumArt(TidalJson.albums(get(TidalPaths.favoriteAlbums(countryCode(), cursor))))

    suspend fun myPlaylists(cursor: String? = null): TidalPage<TidalPlaylist> =
        TidalJson.playlists(get(TidalPaths.myPlaylists(countryCode(), cursor)))

    suspend fun playlistTracks(id: String, cursor: String? = null): TidalPage<TidalTrack> =
        enrich(TidalJson.tracks(get(TidalPaths.playlistItems(id, countryCode(), cursor))))

    /** Personal mixes (need the recommendations.read scope; a 401/403 just means "not granted"). */
    suspend fun dailyMixes(): List<TidalPlaylist> = mixes(TidalPaths.dailyMixes())
    suspend fun discoveryMixes(): List<TidalPlaylist> = mixes(TidalPaths.discoveryMixes())
    suspend fun newReleaseMixes(): List<TidalPlaylist> = mixes(TidalPaths.newReleaseMixes())

    /** Radio mixes seeded by one track. */
    suspend fun trackRadio(trackId: String): List<TidalPlaylist> = mixes(TidalPaths.trackRadio(trackId))

    private suspend fun mixes(path: String): List<TidalPlaylist> =
        enrichPlaylists(TidalJson.playlists(get(path)).items)

    /** Your playlists with their cover art filled in. */
    suspend fun myPlaylistsWithArt(): List<TidalPlaylist> = enrichPlaylists(myPlaylists().items)

    /** List endpoints link playlists without cover art; one batched call adds it. Failure keeps the rows. */
    private suspend fun enrichPlaylists(rows: List<TidalPlaylist>): List<TidalPlaylist> {
        val ids = rows.filter { it.artworkUrl == null }.map { it.id }
        if (ids.isEmpty()) return rows
        val art = runCatching {
            ids.chunked(20).flatMap { TidalJson.playlists(get(TidalPaths.playlistsById(it, countryCode()))).items }
        }.getOrNull()?.associateBy { it.id } ?: return rows
        return rows.map { r -> art[r.id]?.let { a -> r.copy(artworkUrl = a.artworkUrl, trackCount = r.trackCount ?: a.trackCount, name = r.name.ifBlank { a.name }) } ?: r }
    }

    suspend fun albumTracks(id: String, cursor: String? = null): TidalPage<TidalTrack> =
        enrich(TidalJson.tracks(get(TidalPaths.albumItems(id, countryCode(), cursor))))

    /**
     * List endpoints return tracks without their artists; one batched /tracks call fills
     * them in. A failure here keeps the rows as they were rather than losing them.
     */
    private suspend fun enrich(page: TidalPage<TidalTrack>): TidalPage<TidalTrack> {
        val missing = page.items.filter { it.artists.isEmpty() || it.albumId == null }.map { it.id }
        val full = if (missing.isEmpty()) emptyMap() else runCatching {
            missing.chunked(20).flatMap { TidalJson.tracks(get(TidalPaths.tracksById(it, countryCode()))).items }
        }.getOrNull()?.associateBy { it.id }.orEmpty()
        val merged = page.items.map { t -> full[t.id]?.let { f -> f.copy(artworkUrl = f.artworkUrl ?: t.artworkUrl) } ?: t }
        return page.copy(items = trackArt(merged))
    }

    /**
     * Cover art comes from the album's coverArt relationship, which list and search
     * endpoints do not include; one batched /albums?include=coverArt call fills it in.
     */
    private suspend fun trackArt(rows: List<TidalTrack>): List<TidalTrack> {
        val art = coverArt(rows.filter { it.artworkUrl == null }.mapNotNull { it.albumId })
        return rows.map { t -> if (t.artworkUrl == null) t.copy(artworkUrl = art[t.albumId]) else t }
    }

    private suspend fun albumArt(page: TidalPage<TidalAlbum>): TidalPage<TidalAlbum> {
        val art = coverArt(page.items.filter { it.artworkUrl == null }.map { it.id })
        return page.copy(items = page.items.map { a -> if (a.artworkUrl == null) a.copy(artworkUrl = art[a.id]) else a })
    }

    private suspend fun coverArt(albumIds: List<String>): Map<String, String> {
        val ids = albumIds.distinct()
        if (ids.isEmpty()) return emptyMap()
        return ids.chunked(20).flatMap { chunk ->
            runCatching { TidalJson.albumArt(get(TidalPaths.albumsById(chunk, countryCode()))).toList() }.getOrDefault(emptyList())
        }.toMap()
    }

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val bearer = token() ?: throw TidalNotSignedIn()
        val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.api+json")
            setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) throw TidalNotSignedIn("TIDAL refused the request ($code)")
            if (code !in 200..299) {
                // TIDAL's JSON:API error detail says what was wrong; no token is in it.
                val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    ?.let { Regex(""""detail"\s*:\s*"([^"]{1,160})""").find(it)?.groupValues?.get(1) }
                throw IOException("TIDAL API error $code" + (detail?.let { ": $it" } ?: ""))
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val BASE_URL = "https://openapi.tidal.com/v2"
    }
}

class TidalNotSignedIn(message: String = "Not signed in to TIDAL") : IOException(message)

/** Request paths, separated out so their shape is unit tested. */
object TidalPaths {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun page(cursor: String?) = if (cursor.isNullOrBlank()) "" else "&page%5Bcursor%5D=" + enc(cursor)

    fun search(q: String, rel: String, cc: String) =
        "/searchResults?countryCode=" + cc + "&filter%5Bquery%5D=" + enc(q.trim()) + "&include=" + rel

    fun searchPage(id: String, rel: String, cc: String, cursor: String) =
        "/searchResults/" + enc(id) + "/relationships/" + rel + "?countryCode=" + cc + "&include=" + rel + "&page%5Bcursor%5D=" + enc(cursor)

    fun searchTracks(q: String, cc: String, cursor: String? = null) =
        "/searchResults/${enc(q.trim())}/relationships/tracks?countryCode=$cc&include=tracks${page(cursor)}"

    fun searchAlbums(q: String, cc: String, cursor: String? = null) =
        "/searchResults/${enc(q.trim())}/relationships/albums?countryCode=$cc&include=albums${page(cursor)}"

    fun favoriteTracks(cc: String, cursor: String? = null) =
        "/userCollectionTracks/me/relationships/items?countryCode=$cc&include=items${page(cursor)}"

    fun favoriteAlbums(cc: String, cursor: String? = null) =
        "/userCollectionAlbums/me/relationships/items?countryCode=$cc&include=items${page(cursor)}"

    fun myPlaylists(cc: String, cursor: String? = null) =
        "/userCollectionPlaylists/me/relationships/items?countryCode=$cc&include=items${page(cursor)}"

    fun playlistItems(id: String, cc: String, cursor: String? = null) =
        "/playlists/${enc(id)}/relationships/items?countryCode=$cc&include=items${page(cursor)}"

    /** Full track resources with artists and album, for rows whose list endpoint only links them. */
    fun tracksById(ids: List<String>, cc: String) =
        "/tracks?countryCode=$cc&filter%5Bid%5D=" + ids.joinToString(",") { enc(it) } + "&include=artists,albums"

    /** Albums with their cover art. */
    fun albumsById(ids: List<String>, cc: String) =
        "/albums?countryCode=" + cc + "&filter%5Bid%5D=" + ids.joinToString(",") { enc(it) } + "&include=coverArt"

    fun dailyMixes() = "/userDailyMixes/me/relationships/items?include=items"
    fun discoveryMixes() = "/userDiscoveryMixes/me/relationships/items?include=items"
    fun newReleaseMixes() = "/userNewReleaseMixes/me/relationships/items?include=items"
    fun trackRadio(id: String) = "/tracks/" + enc(id) + "/relationships/radio?include=items"
    fun playlistsById(ids: List<String>, cc: String) =
        "/playlists?countryCode=" + cc + "&filter%5Bid%5D=" + ids.joinToString(",") { enc(it) } + "&include=coverArt"

    fun albumItems(id: String, cc: String, cursor: String? = null) =
        "/albums/${enc(id)}/relationships/items?countryCode=$cc&include=items${page(cursor)}"

}
