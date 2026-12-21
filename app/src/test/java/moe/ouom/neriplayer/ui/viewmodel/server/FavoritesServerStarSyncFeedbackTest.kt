package moe.ouom.neriplayer.ui.viewmodel.server

import android.content.res.Resources
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicStarredSyncResult
import moe.ouom.neriplayer.ui.screen.server.formatServerStarSyncFeedback
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class FavoritesServerStarSyncFeedbackTest {
    private fun resources(): Resources = mock(Resources::class.java).also { res ->
        `when`(res.getString(CoreCommonR.string.server_error_forbidden)).thenReturn("forbidden")
        `when`(res.getString(CoreCommonR.string.server_star_sync_failed)).thenReturn("failed")
        `when`(res.getString(CoreCommonR.string.server_star_sync_up_to_date, 5)).thenReturn("up-to-date:5")
        `when`(res.getString(CoreCommonR.string.server_star_sync_added, 2)).thenReturn("added:2")
        `when`(res.getString(CoreCommonR.string.server_star_sync_already, 3)).thenReturn("already:3")
        `when`(res.getString(CoreCommonR.string.server_star_sync_skipped, 1)).thenReturn("skipped:1")
        `when`(res.getString(CoreCommonR.string.server_star_sync_pending, 4)).thenReturn("pending:4")
        `when`(res.getString(CoreCommonR.string.server_star_sync_failed_servers, 1)).thenReturn("servers:1")
    }

    @Test
    fun `formats total failure using protocol error message`() {
        val message = formatServerStarSyncFeedback(
            resources(),
            SubsonicStarredSyncResult(failedProfiles = 1, firstError = SubsonicException.protocol(50))
        )
        assertEquals("forbidden", message)
    }

    @Test
    fun `formats up to date summary when nothing needed starring`() {
        val message = formatServerStarSyncFeedback(
            resources(),
            SubsonicStarredSyncResult(alreadyStarred = 5)
        )
        assertEquals("up-to-date:5", message)
    }

    @Test
    fun `formats partial sync summary with skipped pending and failed server counts`() {
        val message = formatServerStarSyncFeedback(
            resources(),
            SubsonicStarredSyncResult(
                starred = 2,
                alreadyStarred = 3,
                skipped = 1,
                pending = 4,
                failedProfiles = 1
            )
        )
        assertEquals("added:2，already:3，skipped:1，pending:4，servers:1", message)
    }
}
