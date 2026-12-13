# TIDAL source

ReChord can sign in to **your own TIDAL account** and search the TIDAL catalogue, browse your TIDAL playlists and favourite tracks and albums, and play full-length tracks. It uses only TIDAL's official tools:

- **TIDAL Android SDK** ([tidal-sdk-android](https://github.com/tidal-music/tidal-sdk-android), Apache-2.0): `com.tidal.sdk:auth`, `eventproducer` and `player`. TrueTime, which the Player needs, comes from JitPack (already in `settings.gradle.kts`).
- **TIDAL API v2** (`https://openapi.tidal.com/v2`, JSON:API) for search, playlists and collection data.

No unofficial or private TIDAL endpoints are used, no stream URLs are extracted, and nothing touches DRM. Audio is played only by the official, unmodified TIDAL Player (TIDAL Developer Terms I.3).

## 1. Create a TIDAL developer app

1. Sign in at [developer.tidal.com](https://developer.tidal.com/dashboard) and create an app.
2. Add this **redirect URI** exactly:

   ```
   rechord-tidal://auth/callback
   ```

3. Enable these **scopes**: `user.read`, `collection.read`, `playlists.read`, `search.read`, `playback`.
4. Copy the **Client ID**. ReChord does not use a client secret: phone sign-in is Authorization Code + PKCE and TV sign-in is Device Login, neither of which needs one. Don't put a secret in the app.

## 2. Give the build your Client ID

The id is read at build time into `BuildConfig.TIDAL_CLIENT_ID` (app and TV), first match wins:

1. Gradle property: `./gradlew assembleDevDebug -PTIDAL_CLIENT_ID=...`
2. `local.properties` (gitignored): `TIDAL_CLIENT_ID=...`
3. Environment variable: `export TIDAL_CLIENT_ID=...`

Never commit it. Without it the TIDAL row in **Settings → Sources** says "Not configured" and the TV settings hide it.

## 3. Using it

- **Phone / tablet:** Settings → Sources → TIDAL → *Sign in with TIDAL*. TIDAL's login page opens in the browser and returns to ReChord through the redirect URI.
- **Android TV:** Settings → TIDAL → *Sign in with TIDAL* shows a code to enter at link.tidal.com. TIDAL currently documents Device Login as limited to approved clients; if TIDAL refuses it for your client id, the screen says so (sign in on a phone instead).
- **Sign out** clears the tokens from the SDK's encrypted credential store and stops TIDAL playback.

Tokens are stored only by the TIDAL Auth SDK (encrypted). ReChord asks the SDK for a fresh token before every API call and never stores one itself.

## How playback works

TIDAL tracks use a dedicated playback path, separate from ReChord's `PlaybackService`:

- A TIDAL track's media id is `tidal:track:<id>` (`TidalUri`). `TidalRouting` sends these to `TidalPlayback`; ReChord's `SourceResolver` is never asked for them, and TIDAL is deliberately **not** a `SourceKind` in the stream-source walk.
- `TidalPlayback` hands a `MediaProduct(TRACK, id)` to the TIDAL Player's `PlaybackEngine` (load / setNext / play / pause / seek / skipToNext) and keeps a small queue for the list it was started from.
- `TidalPlaybackService` publishes that path through its own Media3 `MediaSession` (via `TidalSessionPlayer`, a command-forwarding facade), so the notification, lock screen and headset buttons work.
- Starting TIDAL pauses ReChord's player through its public MediaSession, and ReChord starting to play pauses TIDAL. Only one plays at a time.

## Limitations for TIDAL tracks

Because the audio never leaves the TIDAL Player, these ReChord features do **not** apply to TIDAL tracks and are not offered for them (`TidalUnsupported`):

| Feature | Why |
| --- | --- |
| Equalizer, spatial audio, loudness processing | ReChord's audio processors are not in the TIDAL Player's pipeline, and the Player must not be modified. |
| AutoMix / crossfade | Needs ReChord's own players and analysis of the decoded audio. |
| Bit-perfect USB DAC (Direct USB) | Needs ReChord's native output path; TIDAL plays through standard Android audio. |
| Downloads and offline audio cache | Not allowed: no offline downloading or caching of TIDAL audio. Only metadata and artwork are cached temporarily (Coil's normal image cache). |
| Google Cast | ReChord's Cast receiver plays ReChord streams; there's no TIDAL stream URL to hand it. |
| Listen Together | Parties sync ReChord's player only. |
| Lyrics, Replay stats, scrobbling, Now Playing skins | The TIDAL screen has its own simple now-playing bar; TIDAL tracks don't enter ReChord's queue. |

Other limits:

- Full-length playback needs a TIDAL subscription; TIDAL reports subscription or region limits as errors, which the now-playing bar shows.
- New TIDAL apps run on a limited request quota until TIDAL approves them.
- TIDAL's developer terms allow non-commercial use. Keep the TIDAL source free of ads and paywalls.

## Why the TIDAL engine has its own Media3 (the crash on play)

TIDAL's player-playback-engine 0.0.80 is compiled against androidx.media3 **1.5.0**. ReChord ships **1.11.0**, and Gradle can put only one Media3 on the classpath. 1.11 isn't binary compatible with what the engine expects:

- `MediaDrmCallback.executeKeyRequest/executeProvisionRequest` now return `MediaDrmCallback.Response`. TIDAL's `TidalMediaDrmCallback` implements the 1.5 versions (returning `byte[]`), so the first licence request throws `AbstractMethodError`.
- The `LoadControl.Parameters` constructor the engine calls no longer exists (`NoSuchMethodError`).
- `ExoPlayer` gained abstract methods that TIDAL's `ExtendedExoPlayer` doesn't implement.

`:tidal-player-shaded` fixes this at build time. It downloads the engine and Media3 1.5.0 from Maven Central and moves Media3's package name to `com.music.bitchord.tidal.media3v15` in that bytecode, so the engine runs on exactly the Media3 it was built for, out of reach of ReChord's 1.11. Only package references are renamed. TIDAL's playback logic, DRM handling and event reporting are unchanged. `TidalEngineBinaryTest` pins this. If TIDAL releases an engine built on a newer Media3, drop the module and depend on `com.tidal.sdk:player` directly again.

Every call into the TIDAL Player is also guarded, so a failure shows a message in the now-playing bar instead of crashing. The Player is built off the main thread, and the media session service is reached through a `MediaController` rather than `startForegroundService`.

## Search tab

When TIDAL is configured, the Search tab's source control reads **YouTube | Library | Addons | TIDAL**. The TIDAL segment searches the catalogue through API v2 and shows results in the same rows as addon results. Tapping one plays it through the TIDAL Player. While signed out, the segment shows a sign-in prompt.

## Attribution

Every TIDAL screen shows "Content provided by TIDAL" and the TIDAL name. Follow TIDAL's current brand guidelines from the developer portal if you change this UI.

## Code map

`app/src/main/java/com/music/bitchord/tidal/` (compiled into the TV app too):

| File | Role |
| --- | --- |
| `TidalConfig.kt` | Client id from BuildConfig, redirect URI, scopes |
| `TidalAccount.kt`, `TidalAuthState.kt` | Sign-in (PKCE / Device Login), sign-out, state |
| `TidalAuthRedirectActivity.kt` | Receives the login redirect |
| `TidalApi.kt`, `TidalJson.kt`, `TidalModels.kt` | API v2 calls and JSON:API mapping |
| `TidalUri.kt` | Media ids, routing, unsupported features |
| `TidalPlayback.kt`, `TidalSessionPlayer.kt`, `TidalPlaybackService.kt` | Playback through the TIDAL Player |
| `TidalScreen.kt` | UI (phone and TV) |

Tests: `app/src/test/java/com/music/bitchord/tidal/`.

> Part of the ReChord docs: see the [Documentation Map](../AGENTS.md#documentation-map).

## Provider switch (phone)

A "Provider ▾" pill at the top right of Home, Local and Search opens a "Listen with" sheet:
YouTube Music (default, today's app unchanged), TIDAL (shown only when a client ID is
configured) and Local Music. The choice is remembered (MusicProviders).

- TIDAL: Home shows Your Daily Mixes, Mixes for you (New Release, Discovery, radio from
  the last TIDAL track played), Your Playlists and Favourite Albums. Library shows
  playlists, favourite tracks and albums. Search defaults to the TIDAL segment.
  Mixes need the recommendations.read scope; if those calls fail (401/403) the mix
  shelves are hidden and the rest of Home still loads.
- Local Music: reuses the existing local-only layout (Local, Library, Search tabs).
- The TV app is unchanged for now.

## Playback through the app's own player (v4)

TIDAL tracks play in ReChord's one player UI. TidalSessionPlayer (a Media3 Player over
TidalPlayback) is an ExternalDeck: while a TIDAL track plays, StableSessionPlayer (the
session's facade) stands it in front of ReChord's MediaSession, so the mini player, full
player, queue, notification, lock screen and headset buttons drive TIDAL. Setting a new
ReChord queue, or ReChord's own deck starting to play, hands the session back and pauses
TIDAL. There is no separate TIDAL service, bar or controls; the full player shows a small
"TIDAL" label under the artist as attribution.

Errors from the TIDAL Player surface in the player with the exception class and message
(release builds strip logcat).

Dependency note: player-playback-engine is excluded in favour of the shaded copy, so
player-streaming-api, which only arrived through it, is declared explicitly. Without it the
Player constructor throws NoClassDefFoundError (the v3 "couldn't start" bug).
TidalPlayerClasspathTest guards this, and R8 no longer has -dontwarn for com.tidal.sdk.

Artwork: track and album cover art comes from the album's coverArt relationship
(artworks files, nearest to 640 px). Listings that do not include it are filled with one
batched /albums?filter[id]=…&include=coverArt call.
