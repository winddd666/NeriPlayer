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
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlaylist
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicBrowseCache
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerPlaylistsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "user")
    private val playlist1 = ServerPlaylist(profile.id, "pl-1", "Chill Mix", "alice", null, 10)
    private val playlist2 = ServerPlaylist(profile.id, "pl-2", "Workout", "bob", null, 5)
    private val ref = ServerSongRef(profile.id, "song-1")
    private val track = SongItem(
        id = ref.numericId, name = "Playlist Song", artist = "Artist", album = "Album",
        albumId = 0L, durationMs = 150_000L, coverUrl = null,
        mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId
    )
    private lateinit var repository: SubsonicRepository

    @Before
    fun setUp() = runTest(dispatcher) {
        Dispatchers.setMain(dispatcher)
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        repository = mock(SubsonicRepository::class.java, Answers.RETURNS_DEFAULTS)
        `when`(repository.accounts).thenReturn(accounts)
        val cache = mock(SubsonicBrowseCache::class.java)
        `when`(cache.updates).thenReturn(MutableStateFlow(0L))
        `when`(repository.browseCache).thenReturn(cache)

        val playlistsKey = ServerBrowseKey(profile.id, profile.revision, "playlists", size = 0)
        ServerLibraryCategory.entries.forEach { category ->
            val key = if (category == ServerLibraryCategory.PLAYLISTS) playlistsKey
            else ServerBrowseKey(profile.id, profile.revision, "catalog-${category.name.lowercase()}", size = 500)
            `when`(repository.catalogKey(profile.id, category)).thenReturn(key)
            `when`(repository.catalog(profile.id, category, false)).thenReturn(ServerBrowsePage(savedAtMs = 100L))
        }
        `when`(repository.catalog(profile.id, ServerLibraryCategory.PLAYLISTS, false)).thenReturn(
            ServerBrowsePage(playlists = listOf(playlist1, playlist2), savedAtMs = 100L)
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `music server vm loads playlists and filters by name or owner`() = runTest(dispatcher) {
        val vm = MusicServerViewModel(repository)
        try {
            runCurrent()
            vm.setCategory(ServerLibraryCategory.PLAYLISTS)
            runCurrent()
            assertEquals(listOf("pl-1", "pl-2"), vm.state.value.playlists.map { it.id })

            vm.search("bob")
            runCurrent()
            assertEquals(listOf("pl-2"), vm.state.value.playlists.map { it.id })
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `detail vm uses playlist key when started in playlist mode`() = runTest(dispatcher) {
        val playlistKey = ServerBrowseKey(profile.id, profile.revision, "playlist", "pl-1", size = 0)
        `when`(repository.playlistKey(profile.id, "pl-1")).thenReturn(playlistKey)
        `when`(repository.browse(playlistKey, false)).thenReturn(ServerBrowsePage(songs = listOf(track), savedAtMs = 100L))

        val vm = ServerAlbumDetailViewModel(repository)
        try {
            vm.start(ServerAlbum(profile.id, "pl-1", "Chill Mix", "alice", null, 10), isPlaylist = true)
            runCurrent()

            assertTrue(vm.state.value.isPlaylist)
            assertEquals(listOf("Playlist Song"), vm.state.value.songs.map { it.name })
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `playlist item keys include each playlist id`() {
        val state = MusicServerState(
            profileId = profile.id,
            category = ServerLibraryCategory.PLAYLISTS,
            playlists = listOf(playlist1, playlist2)
        )
        val keys = musicServerListItemKeys(state, false, true, false, emptyList())
        assertTrue("playlist:pl-1" in keys)
        assertTrue("playlist:pl-2" in keys)
    }
}
