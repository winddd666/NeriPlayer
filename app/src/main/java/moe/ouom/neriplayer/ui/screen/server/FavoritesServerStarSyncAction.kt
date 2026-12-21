package moe.ouom.neriplayer.ui.screen.server

import android.content.res.Resources
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicStarredSyncResult
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton

private const val TAG = "FavoritesServerStarSync"

@Composable
internal fun FavoritesServerStarSyncAction(
    songs: List<SongItem>,
    snackbarHostState: SnackbarHostState,
    repository: SubsonicRepository = AppContainer.subsonicRepository
) {
    val hasServerSongs = remember(songs) { songs.any { ServerSongRef.from(it) != null } }
    if (!hasServerSongs) return
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }

    HapticIconButton(
        onClick = {
            if (syncing) return@HapticIconButton
            syncing = true
            val snapshot = songs.toList()
            scope.launch {
                val message = try {
                    formatServerStarSyncFeedback(resources, repository.syncStarredSongs(snapshot))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    NPLogger.w(TAG, "Sync favorites to music server stars failed", error)
                    resources.getString(subsonicErrorMessageRes(error))
                } finally {
                    syncing = false
                }
                snackbarHostState.showNeriSnackbar(message)
            }
        },
        enabled = !syncing
    ) {
        if (syncing) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.StarOutline,
                contentDescription = stringResource(CoreCommonR.string.server_star_sync_action)
            )
        }
    }
}

internal fun formatServerStarSyncFeedback(
    resources: Resources,
    result: SubsonicStarredSyncResult
): String {
    if (result.totalProcessed == 0 && result.failedProfiles > 0) {
        val errorRes = result.firstError?.let { subsonicErrorMessageRes(it) }
            ?: CoreCommonR.string.server_star_sync_failed
        return resources.getString(errorRes)
    }
    if (result.starred == 0 && result.skipped == 0 && result.pending == 0 && result.failedProfiles == 0) {
        return resources.getString(CoreCommonR.string.server_star_sync_up_to_date, result.alreadyStarred)
    }
    val parts = buildList {
        if (result.starred > 0) add(resources.getString(CoreCommonR.string.server_star_sync_added, result.starred))
        if (result.alreadyStarred > 0) add(resources.getString(CoreCommonR.string.server_star_sync_already, result.alreadyStarred))
        if (result.skipped > 0) add(resources.getString(CoreCommonR.string.server_star_sync_skipped, result.skipped))
        if (result.pending > 0) add(resources.getString(CoreCommonR.string.server_star_sync_pending, result.pending))
        if (result.failedProfiles > 0) {
            add(resources.getString(CoreCommonR.string.server_star_sync_failed_servers, result.failedProfiles))
        }
    }
    return parts.joinToString("，")
}
