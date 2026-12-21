package moe.ouom.neriplayer.ui.screen.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlaylist
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.savedString
import moe.ouom.neriplayer.ui.viewmodel.server.ServerAlbumDetailViewModel
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

internal val LocalServerPlaylistOpener = compositionLocalOf<((ServerPlaylist) -> Unit)?> { null }

internal fun serverPlaylistDetailKey(playlist: ServerPlaylist): String =
    "server-playlist:${playlist.profileId.length}:${playlist.profileId}${playlist.id}"

internal val serverPlaylistSummarySaver = mapSaver<ServerPlaylist?>(
    save = { playlist ->
        playlist?.let {
            mapOf(
                "profileId" to it.profileId,
                "id" to it.id,
                "name" to it.name,
                "owner" to it.owner,
                "coverUrl" to it.coverUrl,
                "songCount" to it.songCount,
                "durationSec" to it.durationSec,
                "isPublic" to it.isPublic,
                "comment" to it.comment
            )
        }.orEmpty()
    },
    restore = { saved ->
        val profileId = saved.savedNonBlankString("profileId")
        val id = saved.savedNonBlankString("id")
        if (profileId == null || id == null) null else ServerPlaylist(
            profileId = profileId,
            id = id,
            name = saved.savedString("name").orEmpty(),
            owner = saved.savedString("owner").orEmpty(),
            coverUrl = saved.savedString("coverUrl"),
            songCount = saved.savedNumber("songCount")?.toInt()?.coerceAtLeast(0) ?: 0,
            durationSec = saved.savedNumber("durationSec")?.toLong()?.coerceAtLeast(0L) ?: 0L,
            isPublic = saved["isPublic"] as? Boolean ?: false,
            comment = saved.savedString("comment")
        )
    }
)

@Composable
internal fun ServerPlaylistRow(
    playlist: ServerPlaylist,
    offlineMode: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(NeriDesign.tokens.cardShape).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            Modifier.size(60.dp),
            shape = NeriDesign.tokens.coverSmallShape,
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            if (playlist.coverUrl.isNullOrBlank()) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Outlined.QueueMusic, null)
                }
            } else {
                AsyncImage(
                    model = offlineCachedImageRequest(LocalContext.current, playlist.coverUrl, offlineMode = offlineMode),
                    contentDescription = null,
                    contentScale = ContentScale.Crop
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val subtitle = playlist.owner.takeIf { it.isNotBlank() } ?: playlist.comment.orEmpty()
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                pluralStringResource(AppR.plurals.explore_song_count, playlist.songCount, playlist.songCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        )
    }
}

@Composable
fun ServerPlaylistDetailScreen(
    playlist: ServerPlaylist,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean = false
) {
    val header = ServerAlbum(
        profileId = playlist.profileId,
        id = playlist.id,
        name = playlist.name,
        artist = playlist.owner.ifBlank { playlist.comment.orEmpty() },
        coverUrl = playlist.coverUrl,
        songCount = playlist.songCount
    )
    val vm: ServerAlbumDetailViewModel = viewModel(key = serverPlaylistDetailKey(playlist))
    ServerAlbumDetailScreen(
        album = header,
        onBack = onBack,
        onSongClick = onSongClick,
        offlineMode = offlineMode,
        vm = vm,
        isPlaylist = true
    )
}
