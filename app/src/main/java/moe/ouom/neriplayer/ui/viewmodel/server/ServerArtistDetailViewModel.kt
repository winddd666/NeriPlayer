package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerStarTarget
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.common.R as CoreCommonR

data class ServerArtistDetailState(
    val artist: ServerArtist? = null,
    val revision: Long? = null,
    val albums: List<ServerAlbum> = emptyList(),
    val loading: Boolean = false,
    val error: Int? = null,
    val artistStarred: Boolean = false,
    val artistStarBusy: Boolean = false
)

class ServerArtistDetailViewModel(
    private val repository: SubsonicRepository = AppContainer.subsonicRepository
) : ViewModel() {
    private val mutableState = MutableStateFlow(ServerArtistDetailState())
    val state = mutableState.asStateFlow()
    private var request: Job? = null
    private var starredRequest: Job? = null
    private var accountsRequest: Job? = null
    private var version = 0L
    private var accountsReady = false

    init { loadAccounts() }

    suspend fun observeArtwork() {
        repository.browseCache.updates.collect { updateArtwork() }
    }

    private suspend fun updateArtwork() {
        val snapshot = state.value
        val artist = snapshot.artist ?: return
        val revision = snapshot.revision ?: return
        val updated = try { repository.cachedArtist(artist) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            NPLogger.fallback("ServerArtistDetail", "Cached artist artwork unavailable: artist=${artist.id}", error)
            return
        }
        if (state.value.artist == artist && state.value.revision == revision &&
            repository.accounts.profile(artist.profileId)?.revision == revision) {
            mutableState.value = state.value.copy(artist = updated)
        }
    }

    fun start(artist: ServerArtist) {
        val current = state.value.artist
        val sameArtist = current?.profileId == artist.profileId && current.id == artist.id
        if (sameArtist) {
            mutableState.value = state.value.copy(artist = artist)
        } else {
            request?.cancel()
            starredRequest?.cancel()
            version++
            mutableState.value = ServerArtistDetailState(artist = artist, loading = true)
        }
        if (accountsReady) {
            if (!sameArtist || request?.isActive != true) load(force = false)
        } else if (accountsRequest?.isActive != true) loadAccounts()
    }

    fun retry() {
        if (accountsReady) load(force = true) else loadAccounts()
    }

    fun refresh() = retry()

    private fun loadAccounts() {
        accountsRequest?.cancel()
        mutableState.value = state.value.copy(loading = true, error = null)
        accountsRequest = viewModelScope.launch {
            try {
                repository.accounts.load()
                accountsReady = true
                repository.accounts.profiles.collect { reconcileProfile() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w("ServerArtistDetail", "Load music server accounts failed", error)
                mutableState.value = state.value.copy(
                    loading = false, error = CoreCommonR.string.server_error_load_accounts
                )
            }
        }
    }

    private fun reconcileProfile() {
        val snapshot = state.value
        val artist = snapshot.artist ?: return
        val profile = repository.accounts.profile(artist.profileId)
        if (profile == null) {
            NPLogger.w("ServerArtistDetail", "Server account no longer available: profile=${artist.profileId}, artist=${artist.id}")
            request?.cancel()
            starredRequest?.cancel()
            version++
            mutableState.value = snapshot.copy(
                revision = null, albums = emptyList(), loading = false,
                error = CoreCommonR.string.server_unavailable, artistStarred = false
            )
        } else if (snapshot.revision != profile.revision) {
            request?.cancel()
            starredRequest?.cancel()
            version++
            mutableState.value = snapshot.copy(
                artist = artist.copy(fallbackCoverUrl = null),
                revision = profile.revision, albums = emptyList(), loading = true, error = null,
                artistStarred = false
            )
            load(force = false)
        }
    }

    private fun load(force: Boolean) {
        val artist = state.value.artist ?: return
        val revision = repository.accounts.profile(artist.profileId)?.revision
        if (revision == null) {
            reconcileProfile()
            return
        }
        request?.cancel()
        starredRequest?.cancel()
        val requestVersion = ++version
        mutableState.value = state.value.copy(revision = revision, loading = true, error = null)
        starredRequest = viewModelScope.launch { loadStarred(artist, revision, requestVersion, force) }
        request = viewModelScope.launch {
            try {
                val key = repository.artistAlbumsKey(artist.profileId, artist.id)
                val initialArtist = repository.cachedArtist(artist)
                if (!isCurrent(requestVersion, artist, revision)) return@launch
                mutableState.value = state.value.copy(artist = initialArtist)
                repository.cached(key)?.let { cached ->
                    val updated = repository.cachedArtist(artist)
                    if (isCurrent(requestVersion, artist, revision)) {
                        mutableState.value = state.value.copy(artist = updated, albums = cached.albums)
                    }
                }
                val page = repository.artistAlbums(artist.profileId, artist.id, force)
                NPLogger.d("ServerArtistDetail", "Artist loaded: id=${artist.id}, albums=${page.albums.size}")
                val updated = repository.cachedArtist(page.artists.singleOrNull() ?: artist)
                if (!isCurrent(requestVersion, artist, revision)) return@launch
                mutableState.value = state.value.copy(artist = updated, albums = page.albums, loading = false, error = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w("ServerArtistDetail", "Load failed: profile=${artist.profileId}, artist=${artist.id}, force=$force", error)
                if (!isCurrent(requestVersion, artist, revision)) return@launch
                mutableState.value = state.value.copy(loading = false, error = subsonicErrorMessageRes(error))
            }
        }
    }

    private suspend fun loadStarred(artist: ServerArtist, revision: Long, requestVersion: Long, force: Boolean) {
        try {
            val page = repository.starred(artist.profileId, force)
            if (!isCurrent(requestVersion, artist, revision)) return
            mutableState.value = state.value.copy(artistStarred = page.artists.any { it.id == artist.id })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.fallback("ServerArtistDetail", "Load starred state failed: artist=${artist.id}", error)
        }
    }

    suspend fun toggleArtistStar(): Result<Boolean> {
        val snapshot = state.value
        val artist = snapshot.artist ?: return Result.failure(IllegalStateException("No artist loaded"))
        if (snapshot.artistStarBusy) return Result.failure(IllegalStateException("Star mutation in progress"))
        val next = !snapshot.artistStarred
        mutableState.value = snapshot.copy(artistStarBusy = true)
        return try {
            repository.setStarred(ServerStarTarget.Artist(artist.profileId, artist.id), next)
            if (state.value.artist?.profileId == artist.profileId && state.value.artist?.id == artist.id) {
                mutableState.value = state.value.copy(artistStarred = next)
            }
            Result.success(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("ServerArtistDetail", "Toggle artist star failed: artist=${artist.id}, next=$next", error)
            Result.failure(error)
        } finally {
            mutableState.value = state.value.copy(artistStarBusy = false)
        }
    }

    private fun isCurrent(requestVersion: Long, artist: ServerArtist, revision: Long): Boolean =
        requestVersion == version && state.value.artist?.profileId == artist.profileId &&
            state.value.artist?.id == artist.id &&
            repository.accounts.profile(artist.profileId)?.revision == revision
}
