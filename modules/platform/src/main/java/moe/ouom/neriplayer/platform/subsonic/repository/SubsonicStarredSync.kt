package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind

private const val TAG = "NERI-SubsonicStarSync"

/** Result of an explicit additive sync from local favorites to Subsonic starred tracks. */
data class SubsonicStarredSyncResult(
    val starred: Int = 0,
    val alreadyStarred: Int = 0,
    val skipped: Int = 0,
    val pending: Int = 0,
    val failedProfiles: Int = 0,
    val firstError: SubsonicException? = null
) {
    val totalProcessed: Int get() = starred + alreadyStarred + skipped + pending
}

internal fun groupServerFavoriteSongIds(songs: List<SongItem>): Map<String, List<String>> {
    val grouped = linkedMapOf<String, LinkedHashSet<String>>()
    for (song in songs) {
        val ref = ServerSongRef.from(song) ?: continue
        grouped.getOrPut(ref.profileId) { linkedSetOf() }.add(ref.songId)
    }
    return grouped.mapValues { (_, ids) -> ids.toList() }
}

internal fun shouldPauseStarSync(kind: SubsonicFailureKind): Boolean = when (kind) {
    SubsonicFailureKind.NOT_FOUND,
    SubsonicFailureKind.INVALID_RESPONSE -> false
    SubsonicFailureKind.AUTHENTICATION,
    SubsonicFailureKind.FORBIDDEN,
    SubsonicFailureKind.UNSUPPORTED,
    SubsonicFailureKind.RATE_LIMITED,
    SubsonicFailureKind.SERVER,
    SubsonicFailureKind.TIMEOUT,
    SubsonicFailureKind.NETWORK,
    SubsonicFailureKind.TLS,
    SubsonicFailureKind.ACCOUNT_UNAVAILABLE,
    SubsonicFailureKind.CONFIG_CHANGED -> true
}

internal suspend fun syncServerStarredSongs(
    songs: List<SongItem>,
    loadAccounts: suspend () -> Unit,
    hasProfile: (String) -> Boolean,
    fetchStarredIds: suspend (String) -> Set<String>,
    starSong: suspend (String, String) -> Unit,
    invalidateStarred: suspend (String) -> Unit
): SubsonicStarredSyncResult {
    val grouped = groupServerFavoriteSongIds(songs)
    if (grouped.isEmpty()) return SubsonicStarredSyncResult()
    loadAccounts()

    var starred = 0
    var alreadyStarred = 0
    var skipped = 0
    var pending = 0
    var failedProfiles = 0
    var firstError: SubsonicException? = null

    for ((profileId, songIds) in grouped) {
        currentCoroutineContext().ensureActive()
        if (!hasProfile(profileId)) {
            failedProfiles++
            if (firstError == null) firstError = SubsonicException.accountUnavailable()
            continue
        }
        val remoteIds = try {
            fetchStarredIds(profileId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SubsonicException) {
            NPLogger.w(TAG, "读取服务器已标星列表失败: kind=${error.kind}", error)
            failedProfiles++
            if (firstError == null) firstError = error
            continue
        }

        val toStar = songIds.filterNot { it in remoteIds }
        alreadyStarred += songIds.size - toStar.size
        if (toStar.isEmpty()) continue

        val profileResult = uploadMissingStars(profileId, toStar, starSong, invalidateStarred)
        starred += profileResult.starred
        skipped += profileResult.skipped
        pending += profileResult.pending
        if (firstError == null) firstError = profileResult.firstError
    }

    NPLogger.i(
        TAG,
        "服务器标星增量同步结束: starred=$starred, already=$alreadyStarred, skipped=$skipped, pending=$pending, failedProfiles=$failedProfiles"
    )
    return SubsonicStarredSyncResult(
        starred = starred,
        alreadyStarred = alreadyStarred,
        skipped = skipped,
        pending = pending,
        failedProfiles = failedProfiles,
        firstError = firstError
    )
}

private suspend fun uploadMissingStars(
    profileId: String,
    toStar: List<String>,
    starSong: suspend (String, String) -> Unit,
    invalidateStarred: suspend (String) -> Unit
): SubsonicStarredSyncResult {
    var starred = 0
    var skipped = 0
    var pending = 0
    var firstError: SubsonicException? = null
    try {
        for (index in toStar.indices) {
            currentCoroutineContext().ensureActive()
            try {
                starSong(profileId, toStar[index])
                starred++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SubsonicException) {
                if (firstError == null) firstError = error
                if (shouldPauseStarSync(error.kind)) {
                    NPLogger.w(TAG, "服务器标星同步暂停: kind=${error.kind}, remaining=${toStar.size - index}")
                    pending += toStar.size - index
                    break
                }
                NPLogger.w(TAG, "跳过无法标星的服务器歌曲: kind=${error.kind}")
                skipped++
            }
        }
    } finally {
        if (starred > 0) {
            withContext(NonCancellable) { invalidateStarred(profileId) }
        }
    }
    return SubsonicStarredSyncResult(
        starred = starred,
        skipped = skipped,
        pending = pending,
        firstError = firstError
    )
}
