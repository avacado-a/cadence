package com.cadence.music.data.model

import kotlinx.serialization.Serializable

@Serializable
data class MoodChip(
    val title: String,
    val params: String,
    val isSelected: Boolean = false,
)

@Serializable
sealed interface BrowseItem {
    val id: String
    val title: String
    val subtitle: String
    val thumbnailUrl: String

    @Serializable
    data class SongItem(
        val track: Track,
    ) : BrowseItem {
        override val id: String get() = track.id
        override val title: String get() = track.title
        override val subtitle: String get() = track.artistDisplay
        override val thumbnailUrl: String get() = track.thumbnailUrl
    }

    @Serializable
    data class VideoItem(
        val track: Track,
    ) : BrowseItem {
        override val id: String get() = track.id
        override val title: String get() = track.title
        override val subtitle: String get() = track.artistDisplay
        override val thumbnailUrl: String get() = track.thumbnailUrl
    }

    @Serializable
    data class AlbumItem(
        override val id: String,
        override val title: String,
        override val subtitle: String,
        override val thumbnailUrl: String,
        val browseId: String = id,
        val year: String? = null,
        val isExplicit: Boolean = false,
    ) : BrowseItem

    @Serializable
    data class PlaylistItem(
        override val id: String,
        override val title: String,
        override val subtitle: String,
        override val thumbnailUrl: String,
        val browseId: String = id,
        val trackCountText: String? = null,
    ) : BrowseItem

    @Serializable
    data class ArtistItem(
        override val id: String,
        override val title: String,
        override val subtitle: String,
        override val thumbnailUrl: String,
        val browseId: String = id,
    ) : BrowseItem
}

enum class ShelfLayout {
    CAROUSEL,
    QUICK_PICKS_GRID,
}

data class HomeSection(
    val title: String,
    val strapline: String? = null,
    val items: List<BrowseItem>,
    val browseId: String? = null,
    val layout: ShelfLayout = ShelfLayout.CAROUSEL,
)

data class HomeFeed(
    val moodChips: List<MoodChip> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val continuation: String? = null,
)

enum class SearchFilter(val label: String, val params: String?) {
    ALL("All", null),
    SONGS("Songs", "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"),
    VIDEOS("Videos", "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"),
    ALBUMS("Albums", "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"),
    ARTISTS("Artists", "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"),
    PLAYLISTS("Playlists", "Eg-KAQwIABAAGAAgACgBMAVKChAJEAoQBRAEEAM%3D"),
}

data class SearchSection(
    val title: String,
    val items: List<BrowseItem>,
)

data class SearchResults(
    val sections: List<SearchSection> = emptyList(),
)

data class PlaylistDetail(
    val id: String,
    val title: String,
    val subtitle: String,
    val description: String? = null,
    val thumbnailUrl: String,
    val trackCountText: String? = null,
    val isEditable: Boolean = false,
    val tracks: List<Track> = emptyList(),
)

data class AlbumDetail(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String? = null,
    val year: String? = null,
    val thumbnailUrl: String,
    val tracks: List<Track> = emptyList(),
)

data class ArtistDetail(
    val id: String,
    val name: String,
    val description: String? = null,
    val subscriberCount: String? = null,
    val isSubscribed: Boolean = false,
    val thumbnailUrl: String,
    val topSongs: List<Track> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
)

data class UpNextResult(
    val tracks: List<Track> = emptyList(),
    val lyricsBrowseId: String? = null,
    val relatedBrowseId: String? = null,
    val automixPlaylistId: String? = null,
    val currentCounterpartId: String? = null,
    val continuation: String? = null,
)
