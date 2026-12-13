package com.music.bitchord.tidal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Pure mapping from TIDAL API v2 JSON:API documents to ReChord's small TIDAL models.
 * No network here, so it is unit tested against fixture documents.
 */
object TidalJson {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private data class Ref(val type: String, val id: String)

    private class Doc(root: JsonObject) {
        val data: List<JsonObject> = when (val d = root["data"]) {
            is JsonArray -> d.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(d)
            else -> emptyList()
        }
        val included: Map<Ref, JsonObject> = (root["included"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { o -> o.ref()?.let { it to o } }
            .toMap()
        val next: String? = ((root["links"] as? JsonObject)?.get("meta") as? JsonObject)
            ?.str("nextCursor")
            ?: (root["links"] as? JsonObject)?.str("next")?.let(::cursorFrom)

        fun resolve(ref: Ref): JsonObject? = included[ref]
        fun related(o: JsonObject, name: String): List<JsonObject> = o.refs(name).mapNotNull(::resolve)
    }

    fun parseDocument(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

    /**
     * /searchResults?filter[query]=… returns one searchResults resource whose [rel]
     * relationship links the hits. Re-shaped into a plain collection document (hits as data,
     * the same included, the relationship's links) so [tracks] and [albums] read it; the
     * opaque search id comes back for paging through /searchResults/{id}/relationships/[rel].
     */
    fun searchRelationship(text: String, rel: String): Pair<String?, String> {
        val root = parseDocument(text)
        val data = root["data"] as? JsonObject
        val r = (data?.get("relationships") as? JsonObject)?.get(rel) as? JsonObject
        val reshaped = JsonObject(
            buildMap {
                put("data", r?.get("data") ?: JsonArray(emptyList()))
                root["included"]?.let { put("included", it) }
                r?.get("links")?.let { put("links", it) }
            },
        )
        return data?.str("id") to reshaped.toString()
    }

    /** Search results / collection items / playlist items whose data are track references or tracks. */
    fun tracks(text: String): TidalPage<TidalTrack> {
        val doc = Doc(parseDocument(text))
        val items = doc.data.mapNotNull { item ->
            val full = if (item["attributes"] != null) item else item.ref()?.let(doc::resolve)
            full?.takeIf { it.str("type") == "tracks" }?.let { track(it, doc) }
        }
        return TidalPage(items, doc.next)
    }

    fun albums(text: String): TidalPage<TidalAlbum> {
        val doc = Doc(parseDocument(text))
        val items = doc.data.mapNotNull { item ->
            val full = if (item["attributes"] != null) item else item.ref()?.let(doc::resolve)
            full?.takeIf { it.str("type") == "albums" }?.let { o ->
                val a = o.attrs()
                TidalAlbum(
                    id = o.str("id") ?: return@let null,
                    title = a?.str("title") ?: return@let null,
                    artists = doc.related(o, "artists").mapNotNull { it.attrs()?.str("name") },
                    trackCount = a.int("numberOfItems"),
                    artworkUrl = artwork(doc.related(o, "coverArt").firstOrNull()),
                )
            }
        }
        return TidalPage(items, doc.next)
    }

    fun playlists(text: String): TidalPage<TidalPlaylist> {
        val doc = Doc(parseDocument(text))
        val items = doc.data.mapNotNull { item ->
            val full = if (item["attributes"] != null) item else item.ref()?.let(doc::resolve)
            full?.takeIf { it.str("type") == "playlists" }?.let { o ->
                val a = o.attrs()
                TidalPlaylist(
                    id = o.str("id") ?: return@let null,
                    name = a?.str("name") ?: return@let null,
                    trackCount = a.int("numberOfItems"),
                    artworkUrl = artwork(doc.related(o, "coverArt").firstOrNull()),
                )
            }
        }
        return TidalPage(items, doc.next)
    }

    private fun track(o: JsonObject, doc: Doc): TidalTrack? {
        val a = o.attrs() ?: return null
        val albumRef = o.refs("albums").firstOrNull()
        val album = albumRef?.let(doc::resolve)
        val version = a.str("version")?.takeIf { it.isNotBlank() }
        val title = a.str("title") ?: return null
        return TidalTrack(
            id = o.str("id") ?: return null,
            title = if (version != null) "$title ($version)" else title,
            artists = doc.related(o, "artists").mapNotNull { it.attrs()?.str("name") },
            album = album?.attrs()?.str("title"),
            durationSec = isoDurationSeconds(a.str("duration")),
            explicit = (a["explicit"] as? JsonPrimitive)?.booleanOrNull == true,
            artworkUrl = album?.let { artwork(doc.related(it, "coverArt").firstOrNull()) },
            albumId = albumRef?.id,
        )
    }

    /**
     * Picks the image closest to 640 px wide from an artworks resource. Video artworks are
     * skipped; files without a width still count, after the sized ones.
     */
    internal fun artwork(art: JsonObject?): String? {
        val a = art?.attrs() ?: return null
        if (a.str("mediaType")?.equals("VIDEO", ignoreCase = true) == true) return null
        val files = (a["files"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val sized = files.mapNotNull { f ->
            val href = f.str("href")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val type = f.str("type")
            if (type != null && !type.startsWith("image")) return@mapNotNull null
            val w = (f["meta"] as? JsonObject)?.int("width") ?: 0
            href to w
        }
        if (sized.isEmpty()) return null
        return sized.filter { it.second > 0 }.minByOrNull { kotlin.math.abs(it.second - 640) }?.first
            ?: sized.first().first
    }

    /** Album id to cover URL, from an /albums?include=coverArt document. */
    fun albumArt(text: String): Map<String, String> =
        albums(text).items.mapNotNull { a -> a.artworkUrl?.let { a.id to it } }.toMap()

    /** ISO 8601 durations as TIDAL sends them, e.g. PT3M5S, PT1H2M, PT45.5S. */
    fun isoDurationSeconds(value: String?): Int? {
        if (value.isNullOrBlank()) return null
        val m = Regex("""^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$""").matchEntire(value.trim())
            ?: return null
        val (d, h, min, s) = m.destructured
        if (d.isEmpty() && h.isEmpty() && min.isEmpty() && s.isEmpty()) return null
        return (d.toIntOrNull() ?: 0) * 86400 + (h.toIntOrNull() ?: 0) * 3600 +
            (min.toIntOrNull() ?: 0) * 60 + (s.toDoubleOrNull() ?: 0.0).toInt()
    }

    fun cursorFrom(next: String): String? =
        Regex("""page%5Bcursor%5D=([^&]+)|page\[cursor]=([^&]+)""").find(next)?.let { r ->
            r.groupValues[1].ifEmpty { r.groupValues[2] }
        }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonObject.attrs(): JsonObject? = this["attributes"] as? JsonObject
    private fun JsonObject.ref(): Ref? {
        val t = str("type") ?: return null
        val i = str("id") ?: return null
        return Ref(t, i)
    }
    private fun JsonObject.refs(name: String): List<Ref> {
        val rel = (this["relationships"] as? JsonObject)?.get(name) as? JsonObject ?: return emptyList()
        return when (val d: JsonElement? = rel["data"]) {
            is JsonArray -> d.mapNotNull { (it as? JsonObject)?.ref() }
            is JsonObject -> listOfNotNull(d.ref())
            else -> emptyList()
        }
    }
}
