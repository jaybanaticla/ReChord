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
        val album = doc.related(o, "albums").firstOrNull()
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
        )
    }

    /** Picks a mid-size image from an artworks resource (files are listed largest first). */
    private fun artwork(art: JsonObject?): String? {
        val files = (art?.attrs()?.get("files") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        if (files.isEmpty()) return null
        val sized = files.mapNotNull { f ->
            val href = f.str("href") ?: return@mapNotNull null
            val w = (f["meta"] as? JsonObject)?.int("width") ?: 0
            href to w
        }
        return (sized.filter { it.second in 240..800 }.minByOrNull { it.second } ?: sized.firstOrNull())?.first
    }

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
