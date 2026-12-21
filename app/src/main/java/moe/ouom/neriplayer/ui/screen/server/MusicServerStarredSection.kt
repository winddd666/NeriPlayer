package moe.ouom.neriplayer.ui.screen.server

import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerState

internal fun toggleServerSongFavorite(
    context: Context,
    resources: Resources,
    scope: CoroutineScope,
    repository: LocalPlaylistRepository,
    snackbar: SnackbarHostState,
    song: SongItem,
    onDone: () -> Unit
) {
    scope.launchLocalPlaylistMutation(
        operation = "toggleServerSongFavorite",
        onResult = { result ->
            onDone()
            scope.launch {
                snackbar.showNeriSnackbar(resources.getString(result.fold(
                    onSuccess = { added -> if (added) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed },
                    onFailure = { CoreCommonR.string.server_action_failed }
                )))
            }
        }
    ) {
        val wasFavorite = FavoritesPlaylist.firstOrNull(repository.playlists.value, context)
            ?.songs?.any { it.sameIdentityAs(song) } == true
        if (wasFavorite) repository.removeFromFavorites(song) else repository.addToFavorites(song)
        !wasFavorite
    }
}

internal fun serverStarFeedbackRes(result: Result<Boolean>): Int = result.fold(
    onSuccess = { starred ->
        if (starred) CoreCommonR.string.server_star_added else CoreCommonR.string.server_star_removed
    },
    onFailure = { error ->
        (error as? Exception)?.let { subsonicErrorMessageRes(it) } ?: CoreCommonR.string.server_action_failed
    }
)

internal fun LazyListScope.musicServerStarredItems(
    state: MusicServerState,
    songs: List<SongItem>,
    selectedSongsCount: Int,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    favoriteKeys: Set<String>,
    busyFavorites: Set<String>,
    downloadedKeys: Set<String>,
    currentSong: SongItem?,
    playing: Boolean,
    offlineMode: Boolean,
    downloadPresenceVersion: Int,
    onPlaySongs: (Boolean) -> Unit,
    onExportSongs: (List<SongItem>) -> Unit,
    onDownloadSongs: (List<SongItem>) -> Unit,
    onEnterSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectSong: (SongItem) -> Unit,
    onToggleFavorite: (SongItem) -> Unit,
    onToggleServerStar: (SongItem) -> Unit,
    onAlbumClick: (ServerAlbum) -> Unit,
    onArtistClick: (ServerArtist) -> Unit
) {
    if (songs.isNotEmpty()) {
        if (!selectionMode) {
            item(key = "starred-songs-header") {
                Text(
                    stringResource(CoreCommonR.string.server_tab_songs),
                    Modifier.padding(top = 8.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            item(key = "song-actions") {
                ServerSongActions(
                    songs, selectedSongsCount, false, false, state.hasMore,
                    onPlay = { onPlaySongs(false) }, onShufflePlay = { onPlaySongs(true) },
                    onAddToPlaylist = { onExportSongs(songs.toList()) },
                    onDownload = { onDownloadSongs(songs) },
                    onSelection = onEnterSelection, onSelectAll = onSelectAll
                )
            }
        }
        itemsIndexed(songs, key = { _, song -> "song:${song.stableKey()}" }) { index, song ->
            val key = song.stableKey()
            val songId = ServerSongRef.from(song)?.songId
            MusicServerSongRow(
                song, index + 1, currentSong?.sameIdentityAs(song) == true, playing,
                key in favoriteKeys, key in busyFavorites, selectionMode, key in selectedKeys,
                downloaded = key in downloadedKeys,
                onClick = { PlayerManager.playPlaylist(songs, index) }, onSelect = { onSelectSong(song) },
                onFavorite = { onToggleFavorite(song) }, onAddToPlaylist = { onExportSongs(listOf(song)) },
                onPlayNext = { PlayerManager.addToQueueNext(song) }, onAddToQueue = { PlayerManager.addToQueueEnd(song) },
                onDownload = { onDownloadSongs(listOf(song)) },
                offlineMode = offlineMode,
                downloadPresenceVersion = downloadPresenceVersion,
                serverStarred = songId != null && songId in state.starredSongIds,
                serverStarBusy = songId != null && "song:$songId" in state.busyStarKeys,
                onToggleServerStar = if (songId != null) ({ onToggleServerStar(song) }) else null
            )
        }
    }
    if (!selectionMode && state.albums.isNotEmpty()) {
        item(key = "starred-albums-header") {
            Text(
                stringResource(CoreCommonR.string.server_tab_albums),
                Modifier.padding(top = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleMedium
            )
        }
        items(state.albums, key = { "album:${it.id}" }) { album ->
            ServerAlbumRow(album, offlineMode = offlineMode) { onAlbumClick(album) }
        }
    }
    if (!selectionMode && state.artists.isNotEmpty()) {
        item(key = "starred-artists-header") {
            Text(
                stringResource(CoreCommonR.string.server_tab_artists),
                Modifier.padding(top = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleMedium
            )
        }
        items(state.artists, key = { "artist:${it.id}" }) { artist ->
            ServerArtistRow(artist, offlineMode = offlineMode) { onArtistClick(artist) }
        }
    }
}
