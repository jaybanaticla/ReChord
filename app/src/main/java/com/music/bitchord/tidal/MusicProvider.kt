package com.music.bitchord.tidal

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Who Home, Search and Library are tailored to. Picked from the "Listen with" sheet behind
 * the pill on Home and Search, and remembered. YouTube Music is the default and keeps
 * today's app exactly as it was.
 */
enum class MusicProvider(val label: String, val detail: String) {
    YOUTUBE_MUSIC("YouTube Music", "Quick picks, radio, the full catalogue"),
    TIDAL("TIDAL", "Your mixes, playlists and favourites"),
    LOCAL("Local Music", "Files on this phone"),
    ;

    companion object {
        /** Unknown or unavailable names fall back to YouTube Music rather than failing. */
        fun parse(name: String?, tidalConfigured: Boolean): MusicProvider {
            val p = entries.firstOrNull { it.name == name } ?: YOUTUBE_MUSIC
            return if (p == TIDAL && !tidalConfigured) YOUTUBE_MUSIC else p
        }

        /** The choices the sheet offers in this build. */
        fun available(tidalConfigured: Boolean): List<MusicProvider> =
            entries.filter { it != TIDAL || tidalConfigured }
    }
}

object MusicProviders {
    private const val PREFS = "rechord_music_provider"
    private const val KEY = "provider"
    private const val KEY_LAST_TIDAL = "last_tidal_track"
    private const val KEY_TIDAL_QUALITY = "tidal_quality"

    private var prefs: SharedPreferences? = null
    private val _current = MutableStateFlow(MusicProvider.YOUTUBE_MUSIC)
    val current: StateFlow<MusicProvider> = _current.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _current.value = MusicProvider.parse(p.getString(KEY, null), TidalConfig.isConfigured)
    }

    fun select(provider: MusicProvider) {
        _current.value = provider
        prefs?.edit()?.putString(KEY, provider.name)?.apply()
    }

    /** The TIDAL streaming quality picked in the TIDAL screen; LOSSLESS (FLAC) by default. */
    var tidalQuality: TidalQuality
        get() = TidalQuality.parse(prefs?.getString(KEY_TIDAL_QUALITY, null))
        set(value) { prefs?.edit()?.putString(KEY_TIDAL_QUALITY, value.name)?.apply() }

    /** The last TIDAL track played, which seeds "Radio from your last song" on TIDAL Home. */
    var lastTidalTrackId: String?
        get() = prefs?.getString(KEY_LAST_TIDAL, null)
        set(value) { prefs?.edit()?.putString(KEY_LAST_TIDAL, value)?.apply() }
}

/**
 * TIDAL streaming quality, as the official Player's AudioQuality names it. The Player
 * defaults to LOW (96 kbps AAC), which is why v4 never played FLAC; ReChord asks for
 * LOSSLESS unless the user picks otherwise. TIDAL still decides what the account and
 * track allow, and the full player shows what actually arrived.
 */
enum class TidalQuality(val label: String, val detail: String) {
    HIGH("High", "AAC 320 kbps"),
    LOSSLESS("Lossless", "FLAC up to 16-bit/44.1 kHz"),
    HI_RES_LOSSLESS("Max", "FLAC up to 24-bit/192 kHz"),
    ;

    companion object {
        fun parse(name: String?): TidalQuality = entries.firstOrNull { it.name == name } ?: LOSSLESS
    }
}
