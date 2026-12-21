package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class SubsonicStarredSyncTest {
    private val profileA = SubsonicProfile(
        "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server A", "https://a.example.test/", "userA"
    )
    private val profileB = SubsonicProfile(
        "4f9b7d21-6c10-4e3a-9c52-1a2b3c4d5e6f", "Server B", "https://b.example.test/", "userB"
    )
    private val capturedUrls = mutableListOf<HttpUrl>()

    private fun serverSong(profile: SubsonicProfile, songId: String): SongItem {
        val ref = ServerSongRef(profile.id, songId)
        return SongItem(
            id = ref.numericId, name = "Song $songId", artist = "Artist", album = "Album",
            albumId = 0L, durationMs = 120_000L, coverUrl = null,
            mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId
        )
    }

    private fun localSong(): SongItem = SongItem(
        id = 1001L, name = "Local Track", artist = "Local", album = "Local Album",
        albumId = 0L, durationMs = 100_000L, coverUrl = null, channelId = "netease"
    )

    private fun repository(
        availableProfiles: List<SubsonicProfile>,
        respond: (HttpUrl) -> Pair<Int, JSONObject>
    ): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(availableProfiles))
        for (p in availableProfiles) {
            `when`(accounts.profile(p.id)).thenReturn(p)
            `when`(accounts.credentials(p.id)).thenReturn(SubsonicCredentials(p, "pass"))
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            capturedUrls += chain.request().url
            val (code, body) = respond(chain.request().url)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "ERR")
                .body(body.toString().toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client))
    }

    private fun ok(block: JSONObject.() -> Unit = {}): Pair<Int, JSONObject> =
        200 to JSONObject().put("subsonic-response", JSONObject().put("status", "ok").apply(block))

    private fun failed(protocolCode: Int): Pair<Int, JSONObject> =
        200 to JSONObject().put(
            "subsonic-response",
            JSONObject().put("status", "failed").put("error", JSONObject().put("code", protocolCode))
        )

    @Test
    fun `syncStarredSongs ignores non server songs without network traffic`() = runTest {
        val repo = repository(listOf(profileA)) { ok() }
        val result = repo.syncStarredSongs(listOf(localSong()))

        assertEquals(SubsonicStarredSyncResult(), result)
        assertTrue(capturedUrls.isEmpty())
    }

    @Test
    fun `syncStarredSongs only stars missing tracks never unstars and invalidates cache once`() = runTest {
        val repo = repository(listOf(profileA)) { url ->
            if (url.encodedPath.endsWith("getStarred2.view")) {
                ok {
                    put(
                        "starred2",
                        JSONObject().put(
                            "song",
                            JSONArray()
                                .put(JSONObject().put("id", "s1").put("title", "Already"))
                                .put(JSONObject().put("id", "remote-only").put("title", "Remote Only"))
                        )
                    )
                }
            } else ok()
        }

        val result = repo.syncStarredSongs(
            listOf(
                localSong(),
                serverSong(profileA, "s1"),
                serverSong(profileA, "s2"),
                serverSong(profileA, "s2"), // duplicate must be deduplicated
                serverSong(profileA, "s3")
            )
        )

        assertEquals(2, result.starred)
        assertEquals(1, result.alreadyStarred)
        assertEquals(0, result.skipped)
        assertEquals(0, result.pending)
        assertEquals(0, result.failedProfiles)
        assertNull(result.firstError)
        assertEquals(
            listOf("/rest/getStarred2.view", "/rest/star.view", "/rest/star.view"),
            capturedUrls.map { it.encodedPath }
        )
        assertEquals(listOf("s2", "s3"), capturedUrls.drop(1).map { it.queryParameter("id") })
        assertTrue(capturedUrls.none { it.encodedPath.endsWith("unstar.view") })
    }

    @Test
    fun `syncStarredSongs skips not found tracks and pauses remaining tracks on rate limit`() = runTest {
        val repo = repository(listOf(profileA)) { url ->
            when {
                url.encodedPath.endsWith("getStarred2.view") -> ok { put("starred2", JSONObject()) }
                url.queryParameter("id") == "missing" -> failed(70)
                url.queryParameter("id") == "throttled" -> 429 to JSONObject()
                else -> ok()
            }
        }

        val result = repo.syncStarredSongs(
            listOf(
                serverSong(profileA, "ok-1"),
                serverSong(profileA, "missing"),
                serverSong(profileA, "ok-2"),
                serverSong(profileA, "throttled"),
                serverSong(profileA, "after-throttle")
            )
        )

        assertEquals(2, result.starred)
        assertEquals(1, result.skipped)
        assertEquals(2, result.pending)
        assertEquals(SubsonicFailureKind.NOT_FOUND, result.firstError?.kind)
        // Must stop before sending "after-throttle"
        assertEquals(
            listOf("ok-1", "missing", "ok-2", "throttled"),
            capturedUrls.drop(1).map { it.queryParameter("id") }
        )
    }

    @Test
    fun `syncStarredSongs isolates unavailable or failing profile without blocking other profiles`() = runTest {
        val repo = repository(listOf(profileB)) { url ->
            if (url.encodedPath.endsWith("getStarred2.view")) ok { put("starred2", JSONObject()) }
            else ok()
        }

        val result = repo.syncStarredSongs(
            listOf(
                serverSong(profileA, "a1"),
                serverSong(profileB, "b1")
            )
        )

        assertEquals(1, result.starred)
        assertEquals(1, result.failedProfiles)
        assertEquals(SubsonicFailureKind.ACCOUNT_UNAVAILABLE, result.firstError?.kind)
        assertEquals(listOf("b1"), capturedUrls.filter { it.encodedPath.endsWith("star.view") }.map { it.queryParameter("id") })
    }
}
