package com.music.bitchord.tidal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

private enum class TidalTab(val label: String) { SEARCH("Search"), PLAYLISTS("Playlists"), TRACKS("Tracks"), ALBUMS("Albums") }

/** A drill-down list: an album's or playlist's tracks. */
private data class TidalOpen(val title: String, val load: suspend () -> List<TidalTrack>)

/**
 * The TIDAL source: sign in with your own TIDAL account, search the catalogue, browse
 * your playlists and favourite tracks/albums, and play through the official TIDAL Player.
 * Works with touch and with a TV remote (on TV, [tv] switches sign-in to Device Login).
 */
@Composable
fun TidalScreen(contentPadding: PaddingValues, tv: Boolean = false, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val auth by TidalAccount.state.collectAsState()
    LaunchedEffect(Unit) { TidalAccount.init(context) }
    if (onBack != null) BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().padding(contentPadding).padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
            Text("TIDAL", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (auth is TidalAuthState.SignedIn) {
                TextButton(onClick = { TidalAccount.signOut(context) }) { Text("Sign out") }
            }
        }
        when (val a = auth) {
            TidalAuthState.NotConfigured -> Message(
                "TIDAL isn't configured in this build.",
                "Add your TIDAL client ID (TIDAL_CLIENT_ID) and rebuild. See docs/tidal.md.",
            )
            TidalAuthState.SignedOut, is TidalAuthState.Failed -> Column {
                Message(
                    "Listen with your TIDAL account",
                    "Search TIDAL and play your playlists and favourites in full. A TIDAL subscription is needed for full-length tracks.",
                )
                if (a is TidalAuthState.Failed) Text(a.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 12.dp))
                Button(onClick = {
                    if (tv) TidalAccount.startDeviceLogin(context) else TidalAccount.startBrowserLogin(context)
                }) { Text("Sign in with TIDAL") }
                Spacer(Modifier.height(16.dp))
                LimitsNote()
            }
            TidalAuthState.Working -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 32.dp)) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("Waiting for TIDAL…")
                TextButton(onClick = { TidalAccount.cancel() }) { Text("Cancel") }
            }
            is TidalAuthState.AwaitingDevice -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 24.dp)) {
                Text("On your phone or computer, go to", style = MaterialTheme.typography.bodyLarge)
                Text(a.verificationUri.removePrefix("https://"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                Text("and enter", style = MaterialTheme.typography.bodyLarge)
                Text(a.userCode, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = { TidalAccount.cancel() }) { Text("Cancel") }
            }
            is TidalAuthState.SignedIn -> Column {
                TidalQualityRow()
                SignedInContent(tv)
            }
        }
    }
}

@Composable
private fun Message(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun LimitsNote() {
    Text(
        "TIDAL tracks play through TIDAL's own player, so " +
            TidalUnsupported.entries.joinToString(", ") { it.label.lowercase() } +
            " aren't available for them.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SignedInContent(tv: Boolean, showSearch: Boolean = true) {
    val tabs = TidalTab.entries.filter { showSearch || it != TidalTab.SEARCH }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(tabs.first()) }
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<TidalOpen?>(null) }
    var tracks by remember { mutableStateOf<List<TidalTrack>>(emptyList()) }
    var albums by remember { mutableStateOf<List<TidalAlbum>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<TidalPlaylist>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val api = TidalAccount.api

    fun load(block: suspend () -> Unit) {
        scope.launch {
            loading = true; error = null
            runCatching { block() }.onFailure { error = it.message ?: "Couldn't reach TIDAL" }
            loading = false
        }
    }

    LaunchedEffect(tab, open) {
        val o = open
        tracks = emptyList(); albums = emptyList(); playlists = emptyList()
        when {
            o != null -> load { tracks = o.load() }
            tab == TidalTab.PLAYLISTS -> load { playlists = api.myPlaylistsWithArt() }
            tab == TidalTab.TRACKS -> load { tracks = api.favoriteTracks().items }
            tab == TidalTab.ALBUMS -> load { albums = api.favoriteAlbums().items }
            tab == TidalTab.SEARCH && query.isNotBlank() -> load { tracks = api.searchTracks(query).items }
        }
    }
    if (open != null) BackHandler { open = null }

    Column(Modifier.fillMaxSize()) {
        if (open == null) {
            TabRow(selectedTabIndex = tabs.indexOf(tab)) {
                tabs.forEach { t -> Tab(selected = tab == t, onClick = { tab = t }, text = { Text(t.label) }) }
            }
            if (tab == TidalTab.SEARCH) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search TIDAL") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (query.isNotBlank()) load { tracks = api.searchTracks(query).items }
                    }),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { open = null }) { Text("‹ Back") }
                Text(open!!.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp))
                else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(playlists, key = { _, p -> "p" + p.id }) { _, p ->
                        Row2(p.artworkUrl, p.name, p.trackCount?.let { "$it tracks" }) {
                            open = TidalOpen(p.name) { api.playlistTracks(p.id).items }
                        }
                    }
                    itemsIndexed(albums, key = { _, a -> "a" + a.id }) { _, a ->
                        Row2(a.artworkUrl, a.title, a.artists.joinToString(", ").ifBlank { null }) {
                            open = TidalOpen(a.title) { api.albumTracks(a.id).items }
                        }
                    }
                    itemsIndexed(tracks, key = { i, t -> "t" + i + t.id }) { i, t ->
                        Row2(t.artworkUrl, t.title, listOfNotNull(t.artistLine.ifBlank { null }, t.durationSec?.let(::mmss)).joinToString(" · ")) {
                            TidalPlayback.play(context, tracks, i)
                        }
                    }
                }
            }
        }
        Attribution()
    }
}

internal fun mmss(s: Int) = "%d:%02d".format(s / 60, s % 60)

@Composable
internal fun Row2(art: String?, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (art != null) AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Shown wherever TIDAL content is listed, per TIDAL's attribution guidelines. */
@Composable
internal fun Attribution() {
    Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text("Content provided by TIDAL", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** TIDAL streaming quality: High (AAC), Lossless (FLAC) or Max (hi-res FLAC). */
@Composable
internal fun TidalQualityRow() {
    var q by remember { mutableStateOf(MusicProviders.tidalQuality) }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text("Streaming quality", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            TidalQuality.entries.forEach { option ->
                androidx.compose.material3.FilterChip(
                    selected = q == option,
                    onClick = { q = option; TidalPlayback.setQuality(option) },
                    label = { Text(option.label) },
                )
            }
        }
        Text(q.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // What TIDAL actually served for the playing track, so quality and previews can be checked.
        val np by TidalPlayback.state.collectAsState()
        np.current?.let { t ->
            val served = listOfNotNull(
                np.presentation?.let { if (it == "PREVIEW") "30-second preview" + (np.previewReason?.let { r -> " ($r)" } ?: "") else "Full track" },
                np.streamInfo,
            ).joinToString(" · ").ifBlank { "waiting for TIDAL…" }
            Text("Now: " + t.title + " — " + served, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}
