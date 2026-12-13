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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private val PillGrey = Color(0xFF1C1C1E)
private val RowGrey = Color(0xFF2C2C2E)
private val Secondary = Color(0xFF8E8E93)

private fun MusicProvider.dot(): Color = when (this) {
    MusicProvider.YOUTUBE_MUSIC -> Color(0xFFFF3B30)
    MusicProvider.TIDAL -> Color.White
    MusicProvider.LOCAL -> Color(0xFF30D158)
}

/**
 * The "Provider ▾" pill at the top right of Home and Search, and the "Listen with" sheet
 * behind it. [onChanged] lets the screen re-point Search when the choice changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderPill(onChanged: (MusicProvider) -> Unit) {
    val context = LocalContext.current
    val current by MusicProviders.current.collectAsState()
    val auth by TidalAccount.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(end = 12.dp)
            .clip(CircleShape)
            .background(PillGrey)
            .clickable { TidalAccount.init(context); open = true }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(current.dot()))
        Spacer(Modifier.width(6.dp))
        Text("${current.label} ▾", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
    if (!open) return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { open = false }, sheetState = sheet, containerColor = PillGrey) {
        Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 34.dp)) {
            Text("Listen with", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Home, Search and Library follow your choice. You can switch any time.",
                color = Secondary, fontSize = 13.sp,
            )
            Spacer(Modifier.height(16.dp))
            MusicProvider.available(TidalConfig.isConfigured).forEach { p ->
                val status = if (p == MusicProvider.TIDAL) {
                    if (auth is TidalAuthState.SignedIn) " · Signed in" else " · Sign in"
                } else ""
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(RowGrey)
                        .clickable {
                            MusicProviders.select(p)
                            onChanged(p)
                            open = false
                            if (p == MusicProvider.TIDAL && auth !is TidalAuthState.SignedIn) {
                                TidalAccount.startBrowserLogin(context)
                            }
                        }
                        .padding(14.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(p.dot()),
                    ) {
                        Text(
                            when (p) { MusicProvider.YOUTUBE_MUSIC -> "▶"; MusicProvider.TIDAL -> "T"; MusicProvider.LOCAL -> "♪" },
                            color = if (p == MusicProvider.YOUTUBE_MUSIC) Color.White else Color.Black,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(p.detail + status, color = Secondary, fontSize = 13.sp, maxLines = 2)
                    }
                    if (p == current) Text("✓", color = Color.White, fontSize = 18.sp)
                }
            }
        }
    }
}

/** Library while TIDAL is the provider: playlists, favourite tracks and albums. */
@Composable
fun TidalLibraryScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val auth by TidalAccount.state.collectAsState()
    LaunchedEffect(Unit) { TidalAccount.init(context) }
    Box(Modifier.fillMaxSize().padding(contentPadding).padding(horizontal = 16.dp)) {
        if (auth is TidalAuthState.SignedIn) SignedInContent(tv = false, showSearch = false) else SignInCard()
    }
}

@Composable
private fun SignInCard() {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Text("Listen with TIDAL", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("Sign in to see your mixes, playlists and favourites.", color = Secondary, fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        Button(onClick = { TidalAccount.startBrowserLogin(context) }) { Text("Sign in with TIDAL") }
    }
}

/** One TIDAL Home shelf: a title and its cards. Empty or failed shelves are not drawn. */
internal data class TidalShelf(val title: String, val items: List<TidalPlaylist>)

/**
 * Loads TIDAL Home. Each shelf is fetched on its own and dropped on any failure — a 401/403
 * from the mixes endpoints (recommendations.read not granted yet) hides the mixes and
 * leaves the rest of Home intact.
 */
internal suspend fun loadTidalHome(api: TidalApi, lastTrackId: String?): List<TidalShelf> = coroutineScope {
    suspend fun safe(block: suspend () -> List<TidalPlaylist>) = runCatching { block() }.getOrDefault(emptyList())
    val daily = async { safe { api.dailyMixes() } }
    val newRelease = async { safe { api.newReleaseMixes() } }
    val discovery = async { safe { api.discoveryMixes() } }
    val radio = async {
        safe {
            val seed = lastTrackId ?: api.favoriteTracks().items.firstOrNull()?.id
            if (seed == null) emptyList() else api.trackRadio(seed).take(1).map { it.copy(name = "Radio from your last song") }
        }
    }
    val playlists = async { safe { api.myPlaylistsWithArt() } }
    buildTidalShelves(daily.await(), newRelease.await(), discovery.await(), radio.await(), playlists.await())
}

/** Pure shelf assembly, unit tested: order, labels and dropping empty shelves. */
internal fun buildTidalShelves(
    daily: List<TidalPlaylist>,
    newRelease: List<TidalPlaylist>,
    discovery: List<TidalPlaylist>,
    radio: List<TidalPlaylist>,
    playlists: List<TidalPlaylist>,
): List<TidalShelf> = listOf(
    TidalShelf("Your Daily Mixes", daily),
    TidalShelf(
        "Mixes for you",
        newRelease.take(1).map { it.copy(name = it.name.ifBlank { "New Release Mix" }) } +
            discovery.take(1).map { it.copy(name = it.name.ifBlank { "Discovery Mix" }) } +
            radio,
    ),
    TidalShelf("Your Playlists", playlists),
).filter { it.items.isNotEmpty() }

/** Home while TIDAL is the provider: mixes, radio, playlists and favourite albums. */
@Composable
fun TidalHomeScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val auth by TidalAccount.state.collectAsState()
    LaunchedEffect(Unit) { TidalAccount.init(context) }
    var shelves by remember { mutableStateOf<List<TidalShelf>?>(null) }
    var albums by remember { mutableStateOf<List<TidalAlbum>>(emptyList()) }
    var open by remember { mutableStateOf<Pair<String, suspend () -> List<TidalTrack>>?>(null) }
    val signedIn = auth is TidalAuthState.SignedIn
    LaunchedEffect(signedIn) {
        if (!signedIn) return@LaunchedEffect
        val api = TidalAccount.api
        shelves = loadTidalHome(api, MusicProviders.lastTidalTrackId)
        albums = runCatching { api.favoriteAlbums().items }.getOrDefault(emptyList())
    }
    Column(Modifier.fillMaxSize().padding(contentPadding)) {
        if (!signedIn) {
            Box(Modifier.padding(horizontal = 18.dp)) { SignInCard() }
            return@Column
        }
        val o = open
        if (o != null) {
            BackHandler { open = null }
            TrackList(o.first, o.second, onBack = { open = null }, modifier = Modifier.weight(1f))
        } else if (shelves == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(shelves.orEmpty(), key = { it.title }) { shelf ->
                    ShelfTitle(shelf.title)
                    LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(shelf.items, key = { it.id }) { p ->
                            Card(p.artworkUrl, p.name, p.trackCount?.let { "$it tracks" } ?: "Mix") {
                                open = p.name to suspend { TidalAccount.api.playlistTracks(p.id).items }
                            }
                        }
                    }
                }
                if (albums.isNotEmpty()) {
                    item(key = "albums") {
                        ShelfTitle("Favourite Albums")
                        LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(albums, key = { it.id }) { a ->
                                Card(a.artworkUrl, a.title, a.artists.joinToString(", ")) {
                                    open = a.title to suspend { TidalAccount.api.albumTracks(a.id).items }
                                }
                            }
                        }
                    }
                }
                if (shelves.orEmpty().isEmpty() && albums.isEmpty()) {
                    item { Text("Nothing here yet. Play something on TIDAL and come back.", color = Secondary, modifier = Modifier.padding(18.dp)) }
                }
                item { Attribution() }
            }
        }
        Box(Modifier.padding(horizontal = 16.dp)) { NowPlayingBar() }
    }
}

@Composable
private fun ShelfTitle(title: String) {
    Text(
        title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 10.dp),
    )
}

@Composable
private fun Card(art: String?, title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.width(132.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box(
            Modifier.size(132.dp).clip(RoundedCornerShape(14.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF2C2C2E), Color(0xFF48484A)))),
        ) {
            if (art != null) AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
        Text(subtitle, color = Secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TrackList(title: String, load: suspend () -> List<TidalTrack>, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tracks by remember(title) { mutableStateOf<List<TidalTrack>?>(null) }
    var failed by remember(title) { mutableStateOf(false) }
    LaunchedEffect(title) {
        runCatching { load() }.onSuccess { tracks = it }.onFailure { failed = true }
    }
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val list = tracks
        when {
            failed -> Text("Couldn't reach TIDAL. Try again.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
            list == null -> Box(Modifier.fillMaxWidth().padding(top = 32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> LazyColumn {
                itemsIndexed(list, key = { i, t -> "$i:${t.id}" }) { i, t ->
                    Row2(t.artworkUrl, t.title, listOfNotNull(t.artistLine.ifBlank { null }, t.durationSec?.let(::mmss)).joinToString(" · ")) {
                        TidalPlayback.play(context, list, i)
                    }
                }
                item { Attribution() }
            }
        }
    }
}
