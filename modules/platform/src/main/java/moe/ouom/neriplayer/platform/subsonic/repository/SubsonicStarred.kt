package moe.ouom.neriplayer.platform.subsonic.repository

import moe.ouom.neriplayer.data.model.server.ServerSongRef

/** Typed target for Subsonic `star.view` / `unstar.view` so ID3 album/artist IDs never collide with `id`. */
sealed interface ServerStarTarget {
    val profileId: String
    val paramKey: String
    val itemId: String
    val logKind: String

    data class Song(val ref: ServerSongRef) : ServerStarTarget {
        override val profileId: String get() = ref.profileId
        override val paramKey: String get() = "id"
        override val itemId: String get() = ref.songId
        override val logKind: String get() = "song"
    }

    data class Album(override val profileId: String, val albumId: String) : ServerStarTarget {
        init {
            require(albumId.isNotEmpty()) { "服务器专辑 ID 为空" }
        }

        override val paramKey: String get() = "albumId"
        override val itemId: String get() = albumId
        override val logKind: String get() = "album"
    }

    data class Artist(override val profileId: String, val artistId: String) : ServerStarTarget {
        init {
            require(artistId.isNotEmpty()) { "服务器歌手 ID 为空" }
        }

        override val paramKey: String get() = "artistId"
        override val itemId: String get() = artistId
        override val logKind: String get() = "artist"
    }
}
