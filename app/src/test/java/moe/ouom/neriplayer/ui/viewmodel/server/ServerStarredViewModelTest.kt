package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.ServerStarTarget
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicBrowseCache
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.ui.screen.server.serverStarFeedbackRes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerStarredViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Test Server", "https://example.test/", "user")
    private val ref = ServerSongRef(profile.id, "song-1")
    private val song = SongItem(
        id = ref.numericId, name = "Starred Song", artist = "Artist A", album = "Album 1",
        albumId = 0L, durationMs = 180_000L, coverUrl = null,
        mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId
    )
    private val album = ServerAlbum(profile.id, "album-1", "Starred Album", "Artist A", null, 5)
    private val artist = ServerArtist(profile.id, "artist-1", "Starred Artist", null, 2)
    private lateinit var repository: SubsonicRepository
    private val cacheUpdates = MutableStateFlow(0L)

    @Before
    fun setUp() = runTest(dispatcher) {
        Dispatchers.setMain(dispatcher)
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        repository = mock(SubsonicRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "cachedArtist" -> invocation.getArgument(0)
                "cachedArtists" -> invocation.getArgument(1)
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        `when`(repository.accounts).thenReturn(accounts)
        val cache = mock(SubsonicBrowseCache::class.java)
        `when`(cache.updates).thenReturn(cacheUpdates)
        `when`(repository.browseCache).thenReturn(cache)

        val starredKey = ServerBrowseKey(profile.id, profile.revision, "starred", size = 0)
        `when`(repository.starredKey(profile.id)).thenReturn(starredKey)
        ServerLibraryCategory.entries.forEach { category ->
            val key = if (category == ServerLibraryCategory.STARRED) starredKey
            else ServerBrowseKey(profile.id, profile.revision, "catalog-${category.name.lowercase()}", size = 500)
            `when`(repository.catalogKey(profile.id, category)).thenReturn(key)
            `when`(repository.catalog(profile.id, category, false)).thenReturn(ServerBrowsePage(savedAtMs = 100L))
        }
        val starredPage = ServerBrowsePage(
            songs = listOf(song),
            albums = listOf(album),
            artists = listOf(artist),
            savedAtMs = 100L
        )
        `when`(repository.catalog(profile.id, ServerLibraryCategory.STARRED, false)).thenReturn(starredPage)
        `when`(repository.starred(profile.id, false)).thenReturn(starredPage)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `music server vm loads starred category and updates state on unstar`() = runTest(dispatcher) {
        val vm = MusicServerViewModel(repository)
        try {
            runCurrent()
            vm.setCategory(ServerLibraryCategory.STARRED)
            runCurrent()

            assertEquals(setOf("song-1"), vm.state.value.starredSongIds)
            assertEquals(setOf("album-1"), vm.state.value.starredAlbumIds)
            assertEquals(setOf("artist-1"), vm.state.value.starredArtistIds)
            assertEquals(1, vm.state.value.songs.size)

            val result = vm.toggleStar(ServerStarTarget.Song(ref), currentlyStarred = true)
            assertEquals(Result.success(false), result)
            assertFalse("song-1" in vm.state.value.starredSongIds)
            assertTrue(vm.state.value.songs.isEmpty())
            assertTrue(vm.state.value.busyStarKeys.isEmpty())
            verify(repository).setStarred(ServerStarTarget.Song(ref), false)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `music server vm preserves starred state when setStarred fails`() = runTest(dispatcher) {
        doAnswer { throw SubsonicException.protocol(50) }
            .`when`(repository).setStarred(ServerStarTarget.Song(ref), false)
        val vm = MusicServerViewModel(repository)
        try {
            runCurrent()
            vm.setCategory(ServerLibraryCategory.STARRED)
            runCurrent()

            val result = vm.toggleStar(ServerStarTarget.Song(ref), currentlyStarred = true)
            assertTrue(result.isFailure)
            assertEquals(CoreCommonR.string.server_error_forbidden, serverStarFeedbackRes(result))
            assertTrue("song-1" in vm.state.value.starredSongIds)
            assertEquals(1, vm.state.value.songs.size)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `album and artist detail viewmodels load and toggle server star state`() = runTest(dispatcher) {
        val albumKey = ServerBrowseKey(profile.id, profile.revision, "album", album.id)
        `when`(repository.browseKey(profile.id, albumId = album.id)).thenReturn(albumKey)
        `when`(repository.browse(albumKey, false)).thenReturn(ServerBrowsePage(songs = listOf(song), savedAtMs = 100L))
        val artistKey = ServerBrowseKey(profile.id, profile.revision, "artist", artist.id, size = 500)
        `when`(repository.artistAlbumsKey(profile.id, artist.id)).thenReturn(artistKey)
        `when`(repository.artistAlbums(profile.id, artist.id, false)).thenReturn(
            ServerBrowsePage(albums = listOf(album), artists = listOf(artist), savedAtMs = 100L)
        )

        val albumVm = ServerAlbumDetailViewModel(repository)
        val artistVm = ServerArtistDetailViewModel(repository)
        try {
            albumVm.start(album)
            artistVm.start(artist)
            runCurrent()

            assertTrue(albumVm.state.value.albumStarred)
            assertEquals(setOf("song-1"), albumVm.state.value.starredSongIds)
            assertTrue(artistVm.state.value.artistStarred)

            assertEquals(Result.success(false), albumVm.toggleAlbumStar())
            assertFalse(albumVm.state.value.albumStarred)
            assertEquals(Result.success(false), albumVm.toggleSongStar(song))
            assertTrue(albumVm.state.value.starredSongIds.isEmpty())

            assertEquals(Result.success(false), artistVm.toggleArtistStar())
            assertFalse(artistVm.state.value.artistStarred)
        } finally {
            albumVm.viewModelScope.cancel()
            artistVm.viewModelScope.cancel()
        }
    }

    @Test
    fun `starred list keys and feedback resource map cleanly`() {
        val state = MusicServerState(
            profileId = profile.id,
            category = ServerLibraryCategory.STARRED,
            albums = listOf(album),
            artists = listOf(artist)
        )
        val keys = musicServerListItemKeys(state, false, true, false, listOf("song-key"))
        assertTrue("starred-songs-header" in keys)
        assertTrue("starred-albums-header" in keys)
        assertTrue("starred-artists-header" in keys)
        assertEquals(CoreCommonR.string.server_star_added, serverStarFeedbackRes(Result.success(true)))
        assertEquals(CoreCommonR.string.server_star_removed, serverStarFeedbackRes(Result.success(false)))
    }
}
