package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicCoverReference
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicCredentials
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class SubsonicPlaylistsTest {
    private val profile = SubsonicProfile(
        "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/music/", "user"
    )
    private val capturedUrls = mutableListOf<HttpUrl>()

    private fun repository(respond: (HttpUrl) -> JSONObject): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "pass"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            capturedUrls += chain.request().url
            val body = respond(chain.request().url)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toString().toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client))
    }

    private fun ok(block: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("subsonic-response", JSONObject().put("status", "ok").apply(block))

    @Test
    fun `playlists parses getPlaylists metadata deduplicates and keeps keys non persistent`() = runTest {
        val repo = repository {
            ok {
                put(
                    "playlists",
                    JSONObject().put(
                        "playlist",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", "pl-1")
                                    .put("name", "Road Trip")
                                    .put("owner", "alice")
                                    .put("songCount", 12)
                                    .put("duration", 2400)
                                    .put("public", true)
                                    .put("coverArt", "pl-cover-1")
                                    .put("comment", "Smart playlist")
                            )
                            .put(JSONObject().put("id", "pl-1").put("name", "Duplicate"))
                    )
                )
            }
        }

        assertFalse(repo.playlistsKey(profile.id).persistent)
        assertFalse(repo.playlistKey(profile.id, "pl-1").persistent)

        val result = repo.playlists(profile.id)
        assertEquals(1, capturedUrls.size)
        assertEquals("/music/rest/getPlaylists.view", capturedUrls.single().encodedPath)
        assertEquals(1, result.size)
        val playlist = result.single()
        assertEquals("pl-1", playlist.id)
        assertEquals("Road Trip", playlist.name)
        assertEquals("alice", playlist.owner)
        assertEquals(12, playlist.songCount)
        assertEquals(2400L, playlist.durationSec)
        assertTrue(playlist.isPublic)
        assertEquals("Smart playlist", playlist.comment)
        assertEquals(SubsonicCoverReference.create(profile, "pl-cover-1"), playlist.coverUrl)

        // Cached within freshness window
        repo.playlists(profile.id)
        assertEquals(1, capturedUrls.size)
    }

    @Test
    fun `playlistSongs reads entry rows and rejects mismatched playlist identity`() = runTest {
        var returnedId = "pl-1"
        val repo = repository { url ->
            assertEquals("/music/rest/getPlaylist.view", url.encodedPath)
            assertEquals("pl-1", url.queryParameter("id"))
            ok {
                put(
                    "playlist",
                    JSONObject()
                        .put("id", returnedId)
                        .put("name", "Road Trip")
                        .put(
                            "entry",
                            JSONArray()
                                .put(JSONObject().put("id", "s1").put("title", "Track 1").put("artist", "Artist").put("album", "Album"))
                                .put(JSONObject().put("id", "s2").put("title", "Track 2").put("artist", "Artist").put("album", "Album"))
                        )
                )
            }
        }

        val songs = repo.playlistSongs(profile.id, "pl-1")
        assertEquals(listOf("Track 1", "Track 2"), songs.map { it.name })

        returnedId = "pl-other"
        try {
            repo.playlistSongs(profile.id, "pl-1", force = true)
            fail("Mismatched playlist id must throw INVALID_RESPONSE")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.INVALID_RESPONSE, error.kind)
        }
    }

    @Test
    fun `playlists rejects missing container and surfaces forbidden error`() = runTest {
        var forbidden = false
        val repo = repository {
            if (forbidden) {
                JSONObject().put(
                    "subsonic-response",
                    JSONObject().put("status", "failed").put("error", JSONObject().put("code", 50))
                )
            } else ok()
        }

        try {
            repo.playlists(profile.id)
            fail("Missing playlists container must throw INVALID_RESPONSE")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.INVALID_RESPONSE, error.kind)
        }

        forbidden = true
        try {
            repo.playlists(profile.id, force = true)
            fail("Protocol 50 must throw FORBIDDEN")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.FORBIDDEN, error.kind)
        }
    }
}
