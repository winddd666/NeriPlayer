package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class SubsonicStarredTest {
    private val profile = SubsonicProfile(
        "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/music/", "user"
    )
    private val ref = ServerSongRef(profile.id, "track-42")
    private val capturedUrls = mutableListOf<HttpUrl>()

    private fun accounts(available: Boolean = true): SubsonicAccounts = mock(SubsonicAccounts::class.java).also {
        `when`(it.profiles).thenReturn(MutableStateFlow(if (available) listOf(profile) else emptyList()))
        `when`(it.profile(profile.id)).thenReturn(if (available) profile else null)
        if (available) {
            `when`(it.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        }
    }

    private fun repository(
        available: Boolean = true,
        respond: (HttpUrl) -> JSONObject
    ): SubsonicRepository {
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
        return SubsonicRepository(accounts(available), SubsonicClient(client))
    }

    private fun okResponse(block: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("subsonic-response", JSONObject().put("status", "ok").apply(block))

    @Test
    fun `starred parses songs albums and artists from getStarred2 and keeps key non persistent`() = runTest {
        val repo = repository {
            okResponse {
                put(
                    "starred2",
                    JSONObject()
                        .put(
                            "song",
                            JSONArray()
                                .put(JSONObject().put("id", "s1").put("title", "Song 1").put("artist", "Artist A").put("album", "Album 1"))
                                .put(JSONObject().put("id", "s1").put("title", "Song 1 Dup"))
                        )
                        .put(
                            "album",
                            JSONArray().put(JSONObject().put("id", "a1").put("name", "Album 1").put("artist", "Artist A").put("songCount", 8))
                        )
                        .put(
                            "artist",
                            JSONArray().put(JSONObject().put("id", "ar1").put("name", "Artist A").put("albumCount", 3))
                        )
                )
            }
        }

        assertFalse(repo.starredKey(profile.id).persistent)
        val page = repo.starred(profile.id)

        assertEquals(1, capturedUrls.size)
        assertEquals("/music/rest/getStarred2.view", capturedUrls.single().encodedPath)
        assertEquals(listOf("Song 1"), page.songs.map { it.name })
        assertEquals(listOf("a1"), page.albums.map { it.id })
        assertEquals(listOf("ar1"), page.artists.map { it.id })

        // Cached within freshness window
        repo.starred(profile.id)
        assertEquals(1, capturedUrls.size)
    }

    @Test
    fun `starred accepts empty starred2 container and rejects missing container`() = runTest {
        var returnValid = true
        val repo = repository {
            if (returnValid) okResponse { put("starred2", JSONObject()) }
            else okResponse()
        }

        val empty = repo.starred(profile.id)
        assertTrue(empty.songs.isEmpty() && empty.albums.isEmpty() && empty.artists.isEmpty())

        returnValid = false
        try {
            repo.starred(profile.id, force = true)
            fail("Missing starred2 container must throw SubsonicException")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.INVALID_RESPONSE, error.kind)
        }
    }

    @Test
    fun `setStarred uses protocol specific id albumId and artistId parameters and invalidates cache`() = runTest {
        val repo = repository { url ->
            if (url.encodedPath.endsWith("getStarred2.view")) {
                okResponse { put("starred2", JSONObject()) }
            } else {
                okResponse()
            }
        }

        repo.starred(profile.id)
        assertEquals(1, capturedUrls.size)

        repo.setStarred(ServerStarTarget.Song(ref), starred = true)
        repo.setStarred(ServerStarTarget.Album(profile.id, "alb-9"), starred = false)
        repo.setStarred(ServerStarTarget.Artist(profile.id, "art-7"), starred = true)

        assertEquals("/music/rest/star.view", capturedUrls[1].encodedPath)
        assertEquals("track-42", capturedUrls[1].queryParameter("id"))
        assertNull(capturedUrls[1].queryParameter("albumId"))
        assertNull(capturedUrls[1].queryParameter("artistId"))

        assertEquals("/music/rest/unstar.view", capturedUrls[2].encodedPath)
        assertEquals("alb-9", capturedUrls[2].queryParameter("albumId"))
        assertNull(capturedUrls[2].queryParameter("id"))

        assertEquals("/music/rest/star.view", capturedUrls[3].encodedPath)
        assertEquals("art-7", capturedUrls[3].queryParameter("artistId"))
        assertNull(capturedUrls[3].queryParameter("id"))

        // Cache was invalidated so next starred() hits network again
        repo.starred(profile.id)
        assertEquals(5, capturedUrls.size)
        assertEquals("/music/rest/getStarred2.view", capturedUrls[4].encodedPath)
    }

    @Test
    fun `setStarred surfaces forbidden protocol failure and unavailable account`() = runTest {
        val forbiddenRepo = repository {
            JSONObject().put(
                "subsonic-response",
                JSONObject().put("status", "failed").put("error", JSONObject().put("code", 50))
            )
        }
        try {
            forbiddenRepo.setStarred(ServerStarTarget.Song(ref), starred = true)
            fail("Expected FORBIDDEN")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.FORBIDDEN, error.kind)
        }

        val unavailableRepo = repository(available = false) { okResponse() }
        try {
            unavailableRepo.setStarred(ServerStarTarget.Song(ref), starred = true)
            fail("Expected ACCOUNT_UNAVAILABLE")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.ACCOUNT_UNAVAILABLE, error.kind)
        }
    }
}
