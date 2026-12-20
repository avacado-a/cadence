package com.cadence.music.network.ytm

import com.cadence.music.data.model.AlbumDetail
import com.cadence.music.data.model.ArtistDetail
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.HomeFeed
import com.cadence.music.data.model.HomeSection
import com.cadence.music.data.model.LikeStatus
import com.cadence.music.data.model.MoodChip
import com.cadence.music.data.model.PlaylistDetail
import com.cadence.music.data.model.SearchResults
import com.cadence.music.data.model.SearchSection
import com.cadence.music.data.model.ShelfLayout
import com.cadence.music.data.model.Track
import com.cadence.music.data.model.UpNextResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object YtmParsers {

    fun parseHomeFeed(root: JsonObject): HomeFeed {
        val singleColumn = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")
            ?: return HomeFeed()
        val tabRenderer = singleColumn.arr("tabs")?.firstOrNull()?.jsonObject?.obj("tabRenderer")
        val sectionList = tabRenderer?.obj("content")?.obj("sectionListRenderer")
            ?: root.obj("continuationContents")?.obj("sectionListContinuation")
            ?: return HomeFeed()

        val chips = mutableListOf<MoodChip>()
        sectionList.obj("header")?.obj("chipCloudRenderer")?.arr("chips")?.forEach { el ->
            val chip = el.jsonObject.obj("chipCloudChipRenderer") ?: return@forEach
            val title = chip.obj("text")?.runsText().orEmpty()
            val params = chip.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("params").orEmpty()
            val selected = chip.bool("isSelected") == true
            if (title.isNotBlank() && params.isNotBlank()) {
                chips += MoodChip(title = title, params = params, isSelected = selected)
            }
        }

        val sections = mutableListOf<HomeSection>()
        sectionList.arr("contents")?.forEach { el ->
            val obj = el.jsonObject
            parseSectionElement(obj, sections)
            obj.obj("itemSectionRenderer")?.arr("contents")?.forEach { nested ->
                parseSectionElement(nested.jsonObject, sections)
            }
        }

        val continuation = sectionList.arr("continuations")?.firstOrNull()
            ?.jsonObject?.obj("nextContinuationData")?.str("continuation")

        return HomeFeed(
            moodChips = chips,
            sections = sections,
            continuation = continuation,
        )
    }

    fun parseSearchResults(root: JsonObject): SearchResults {
        val sections = mutableListOf<SearchSection>()
        val tabs = root.obj("contents")?.obj("tabbedSearchResultsRenderer")?.arr("tabs")
        val selectedTab = tabs?.firstOrNull {
            it.jsonObject.obj("tabRenderer")?.bool("selected") == true
        } ?: tabs?.firstOrNull()
        val sectionList = selectedTab?.jsonObject?.obj("tabRenderer")
            ?.obj("content")?.obj("sectionListRenderer") ?: return SearchResults()

        sectionList.arr("contents")?.forEach { el ->
            val obj = el.jsonObject
            parseSearchSectionElement(obj, sections)
            obj.obj("itemSectionRenderer")?.arr("contents")?.forEach { nested ->
                parseSearchSectionElement(nested.jsonObject, sections)
            }
        }
        return SearchResults(sections)
    }

    private fun parseSectionElement(obj: JsonObject, sections: MutableList<HomeSection>) {
        obj.obj("musicCarouselShelfRenderer")?.let { shelf ->
            parseCarouselShelf(shelf)?.let { sections += it }
        }
        obj.obj("musicShelfRenderer")?.let { shelf ->
            parseMusicShelf(shelf)?.let { sections += it }
        }
        obj.obj("gridRenderer")?.let { grid ->
            parseGridShelf(grid)?.let { sections += it }
        }
    }

    private fun parseSearchSectionElement(obj: JsonObject, sections: MutableList<SearchSection>) {
        obj.obj("musicCardShelfRenderer")?.let { card ->
            val title = card.obj("header")?.obj("musicCardShelfHeaderBasicRenderer")?.obj("title")?.runsText()
                ?: "Top Result"
            val items = mutableListOf<BrowseItem>()
            parseCardShelfTopResult(card)?.let { items += it }
            card.arr("contents")?.forEach { sub ->
                sub.jsonObject.obj("musicResponsiveListItemRenderer")?.let { r ->
                    parseResponsiveItem(r)?.let { items += it }
                }
            }
            if (items.isNotEmpty()) sections += SearchSection(title, items)
        }
        obj.obj("musicShelfRenderer")?.let { shelf ->
            val title = shelf.obj("title")?.runsText()?.ifBlank { null } ?: "Results"
            val items = shelf.arr("contents")?.mapNotNull { sub ->
                sub.jsonObject.obj("musicResponsiveListItemRenderer")?.let { parseResponsiveItem(it) }
            }.orEmpty()
            if (items.isNotEmpty()) sections += SearchSection(title, items)
        }
    }

    fun parseSearchSuggestions(root: JsonObject): List<String> {
        val out = mutableListOf<String>()
        root.arr("contents")?.forEach { section ->
            section.jsonObject.obj("searchSuggestionsSectionRenderer")?.arr("contents")?.forEach { item ->
                val renderer = item.jsonObject.obj("searchSuggestionRenderer") ?: return@forEach
                val text = renderer.obj("suggestion")?.runsText()
                if (!text.isNullOrBlank()) out += text
            }
        }
        return out.distinct()
    }

    fun parsePlaylistDetail(root: JsonObject, playlistId: String): PlaylistDetail {
        val header = root.obj("header")?.obj("musicResponsiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicDetailHeaderRenderer")
            ?: root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
                ?.arr("tabs")?.firstOrNull()?.jsonObject?.obj("tabRenderer")
                ?.obj("content")?.obj("sectionListRenderer")
                ?.arr("contents")?.firstOrNull()?.jsonObject?.obj("musicResponsiveHeaderRenderer")

        val title = header?.obj("title")?.runsText().orEmpty().ifBlank { "Playlist" }
        val subtitle = header?.obj("subtitle")?.runsText().orEmpty()
        val description = header?.obj("description")?.obj("musicDescriptionShelfRenderer")
            ?.obj("description")?.runsText()
        val thumb = header?.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb()
            ?: root.obj("background")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()
        val trackCountText = header?.obj("secondSubtitle")?.runsText()

        val tracks = mutableListOf<Track>()
        val shelfContents = findAllPlaylistShelfItems(root)
        shelfContents.forEach { renderer ->
            val item = parseResponsiveItem(renderer, fallbackThumb = thumb)
            if (item is BrowseItem.SongItem) tracks += item.track
            else if (item is BrowseItem.VideoItem) tracks += item.track
        }

        val isEditable = playlistId.startsWith("VLPL") || playlistId.startsWith("PL") || playlistId == "VLLM"
        return PlaylistDetail(
            id = playlistId,
            title = title,
            subtitle = subtitle,
            description = description,
            thumbnailUrl = thumb,
            trackCountText = trackCountText,
            isEditable = isEditable,
            tracks = tracks,
        )
    }

    fun parseAlbumDetail(root: JsonObject, albumId: String): AlbumDetail {
        val header = root.obj("header")?.obj("musicResponsiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicDetailHeaderRenderer")
            ?: root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
                ?.arr("tabs")?.firstOrNull()?.jsonObject?.obj("tabRenderer")
                ?.obj("content")?.obj("sectionListRenderer")
                ?.arr("contents")?.firstOrNull()?.jsonObject?.obj("musicResponsiveHeaderRenderer")

        val title = header?.obj("title")?.runsText().orEmpty().ifBlank { "Album" }
        val subtitleRuns = header?.obj("subtitle")?.arr("runs")
        val artist = subtitleRuns?.firstOrNull {
            it.jsonObject.obj("navigationEndpoint")?.obj("browseEndpoint") != null
        }?.jsonObject?.str("text") ?: header?.obj("straplineTextOne")?.runsText().orEmpty()
        val artistId = subtitleRuns?.firstOrNull {
            it.jsonObject.obj("navigationEndpoint")?.obj("browseEndpoint") != null
        }?.jsonObject?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
        val year = subtitleRuns?.lastOrNull()?.jsonObject?.str("text")
        val thumb = header?.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()

        val tracks = findAllPlaylistShelfItems(root).mapNotNull { renderer ->
            val item = parseResponsiveItem(renderer, fallbackThumb = thumb, fallbackAlbum = title, fallbackAlbumId = albumId, fallbackArtist = artist)
            when (item) {
                is BrowseItem.SongItem -> item.track
                is BrowseItem.VideoItem -> item.track
                else -> null
            }
        }
        return AlbumDetail(
            id = albumId,
            title = title,
            artist = artist.ifBlank { "Unknown Artist" },
            artistId = artistId,
            year = year,
            thumbnailUrl = thumb,
            tracks = tracks,
        )
    }

    fun parseArtistDetail(root: JsonObject, artistId: String): ArtistDetail {
        val header = root.obj("header")?.obj("musicImmersiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicVisualHeaderRenderer")
            ?: root.obj("header")?.obj("musicHeaderRenderer")
        val name = header?.obj("title")?.runsText().orEmpty().ifBlank { "Artist" }
        val description = header?.obj("description")?.runsText()
        val subCount = header?.obj("subscriptionButton")?.obj("subscribeButtonRenderer")
            ?.obj("subscriberCountText")?.runsText()
        val subscribed = header?.obj("subscriptionButton")?.obj("subscribeButtonRenderer")
            ?.bool("subscribed") == true
        val thumb = header?.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()

        val topSongs = mutableListOf<Track>()
        val sections = mutableListOf<HomeSection>()
        val sectionList = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.jsonObject?.obj("tabRenderer")
            ?.obj("content")?.obj("sectionListRenderer")

        sectionList?.arr("contents")?.forEach { el ->
            val obj = el.jsonObject
            obj.obj("musicShelfRenderer")?.let { shelf ->
                parseMusicShelf(shelf)?.let { s ->
                    sections += s
                    s.items.forEach { item ->
                        if (item is BrowseItem.SongItem) topSongs += item.track
                        else if (item is BrowseItem.VideoItem) topSongs += item.track
                    }
                }
            }
            obj.obj("musicCarouselShelfRenderer")?.let { shelf ->
                parseCarouselShelf(shelf)?.let { sections += it }
            }
        }

        return ArtistDetail(
            id = artistId,
            name = name,
            description = description,
            subscriberCount = subCount,
            isSubscribed = subscribed,
            thumbnailUrl = thumb,
            topSongs = topSongs,
            sections = sections,
        )
    }

    fun parseUpNext(root: JsonObject): UpNextResult {
        val singleCol = root.obj("contents")?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?: return UpNextResult()
        val tabbed = singleCol.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
        val tabs = tabbed?.arr("tabs") ?: return UpNextResult()

        var lyricsBrowseId: String? = null
        var relatedBrowseId: String? = null
        val tracks = mutableListOf<Track>()
        var automixPlaylistId: String? = null
        var counterpartId: String? = null
        var continuation: String? = null

        tabs.forEachIndexed { idx, tabEl ->
            val tabRenderer = tabEl.jsonObject.obj("tabRenderer") ?: return@forEachIndexed
            val title = tabRenderer.str("title").orEmpty()
            val browseId = tabRenderer.obj("endpoint")?.obj("browseEndpoint")?.str("browseId")
            when {
                title.equals("Lyrics", ignoreCase = true) -> lyricsBrowseId = browseId
                title.equals("Related", ignoreCase = true) -> relatedBrowseId = browseId
                idx == 0 || title.equals("Up next", ignoreCase = true) -> {
                    val queueRenderer = tabRenderer.obj("content")
                        ?.obj("musicQueueRenderer")?.obj("content")
                        ?.obj("playlistPanelRenderer")
                    queueRenderer?.arr("contents")?.forEach { itemEl ->
                        val itemObj = itemEl.jsonObject
                        val wrapper = itemObj.obj("playlistPanelVideoWrapperRenderer")
                        val primary = wrapper?.obj("primaryRenderer")?.obj("playlistPanelVideoRenderer")
                            ?: itemObj.obj("playlistPanelVideoRenderer")
                        val counterpart = wrapper?.arr("counterpart")?.firstOrNull()?.jsonObject
                            ?.obj("counterpartRenderer")?.obj("playlistPanelVideoRenderer")
                        val cId = counterpart?.str("videoId")
                        primary?.let { p ->
                            val t = parsePlaylistPanelVideo(p, cId)
                            if (t != null) {
                                tracks += t
                                if (p.bool("selected") == true && cId != null) {
                                    counterpartId = cId
                                }
                            }
                        }
                        itemObj.obj("automixPreviewVideoRenderer")?.obj("content")
                            ?.obj("automixPlaylistVideoRenderer")?.obj("navigationEndpoint")
                            ?.obj("watchPlaylistEndpoint")?.str("playlistId")?.let {
                                automixPlaylistId = it
                            }
                    }
                    queueRenderer?.arr("continuations")?.forEach { cEl ->
                        val cObj = cEl.jsonObject
                        val token = cObj.obj("nextRadioContinuationData")?.str("continuation")
                            ?: cObj.obj("nextContinuationData")?.str("continuation")
                        if (!token.isNullOrBlank()) continuation = token
                    }
                }
            }
        }

        return UpNextResult(
            tracks = tracks,
            lyricsBrowseId = lyricsBrowseId,
            relatedBrowseId = relatedBrowseId,
            automixPlaylistId = automixPlaylistId,
            currentCounterpartId = counterpartId,
            continuation = continuation,
        )
    }

    fun parseYtmLyrics(root: JsonObject): Pair<List<Pair<Long, String>>, String?> {
        val timed = mutableListOf<Pair<Long, String>>()
        var plain: String? = null
        val contents = root.obj("contents")?.obj("sectionListRenderer")?.arr("contents")
        contents?.forEach { el ->
            val obj = el.jsonObject
            obj.obj("musicDescriptionShelfRenderer")?.let { shelf ->
                plain = shelf.obj("description")?.runsText()
            }
            obj.obj("musicTimedLyricsRenderer")?.arr("timedLyricsData")?.forEach { lineEl ->
                val lineObj = lineEl.jsonObject
                val text = lineObj.str("lyricLine").orEmpty()
                val startMs = lineObj.obj("cueRange")?.str("startTimeMilliseconds")?.toLongOrNull() ?: 0L
                if (text.isNotBlank()) timed += startMs to text
            }
        }
        return timed to plain
    }

    fun parseAccountInfo(root: JsonObject): Triple<String, String, String>? {
        val header = root.arr("actions")?.firstOrNull()?.jsonObject
            ?.obj("openPopupAction")?.obj("popup")
            ?.obj("multiPageMenuRenderer")?.obj("header")
            ?.obj("activeAccountHeaderRenderer") ?: return null
        val name = header.obj("accountName")?.runsText().orEmpty()
        val email = header.obj("email")?.runsText().orEmpty()
        val avatar = header.obj("accountPhoto")?.arr("thumbnails")?.lastOrNull()
            ?.jsonObject?.str("url").orEmpty()
        if (name.isBlank() && email.isBlank()) return null
        return Triple(name, email, avatar)
    }

    private fun parseCarouselShelf(shelf: JsonObject): HomeSection? {
        val header = shelf.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
            ?: shelf.obj("header")?.obj("musicCarouselShelfBasicRenderer")
        val title = header?.obj("title")?.runsText()?.ifBlank { null } ?: return null
        val strapline = header.obj("strapline")?.runsText()
        val browseId = header.obj("moreContentButton")?.obj("buttonRenderer")
            ?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
        val items = mutableListOf<BrowseItem>()
        var isQuickPicks = title.contains("Quick picks", ignoreCase = true)
        shelf.arr("contents")?.forEach { el ->
            val obj = el.jsonObject
            obj.obj("musicTwoRowItemRenderer")?.let { r ->
                parseTwoRowItem(r)?.let { items += it }
            }
            obj.obj("musicResponsiveListItemRenderer")?.let { r ->
                isQuickPicks = true
                parseResponsiveItem(r)?.let { items += it }
            }
            obj.obj("musicMultiRowListItemRenderer")?.let { r ->
                parseMultiRowItem(r)?.let { items += it }
            }
            obj.obj("musicNavigationButtonRenderer")?.let { r ->
                parseNavigationButton(r)?.let { items += it }
            }
        }
        if (items.isEmpty()) return null
        return HomeSection(
            title = title,
            strapline = strapline,
            items = items,
            browseId = browseId,
            layout = if (isQuickPicks) ShelfLayout.QUICK_PICKS_GRID else ShelfLayout.CAROUSEL,
        )
    }

    private fun parseMusicShelf(shelf: JsonObject): HomeSection? {
        val title = shelf.obj("title")?.runsText() ?: "Items"
        val items = shelf.arr("contents")?.mapNotNull { el ->
            el.jsonObject.obj("musicResponsiveListItemRenderer")?.let { parseResponsiveItem(it) }
        }.orEmpty()
        if (items.isEmpty()) return null
        return HomeSection(title = title, items = items, layout = ShelfLayout.CAROUSEL)
    }

    private fun parseGridShelf(grid: JsonObject): HomeSection? {
        val title = grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title")?.runsText() ?: "Library"
        val items = grid.arr("items")?.mapNotNull { el ->
            val obj = el.jsonObject
            obj.obj("musicTwoRowItemRenderer")?.let { parseTwoRowItem(it) }
                ?: obj.obj("musicNavigationButtonRenderer")?.let { parseNavigationButton(it) }
        }.orEmpty()
        if (items.isEmpty()) return null
        return HomeSection(title = title, items = items, layout = ShelfLayout.CAROUSEL)
    }

    private fun parseMultiRowItem(r: JsonObject): BrowseItem? {
        val title = r.obj("title")?.runsText()?.ifBlank { null } ?: return null
        val subtitle = r.obj("subtitle")?.runsText().orEmpty()
        val thumb = r.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()
        val watch = r.obj("onTap")?.obj("watchEndpoint")
        if (watch != null) {
            val videoId = watch.str("videoId") ?: return null
            return BrowseItem.SongItem(
                Track(
                    id = videoId,
                    title = title,
                    artists = listOfNotNull(subtitle.substringBefore("•").trim().ifBlank { null }),
                    thumbnailUrl = thumb,
                    subtitleText = subtitle,
                )
            )
        }
        val browseId = r.obj("onTap")?.obj("browseEndpoint")?.str("browseId") ?: return null
        return BrowseItem.PlaylistItem(id = browseId, title = title, subtitle = subtitle, thumbnailUrl = thumb)
    }

    private fun parseNavigationButton(r: JsonObject): BrowseItem? {
        val title = r.obj("buttonText")?.runsText()?.ifBlank { null } ?: return null
        val browseId = r.obj("clickCommand")?.obj("browseEndpoint")?.str("browseId") ?: return null
        return BrowseItem.PlaylistItem(id = browseId, title = title, subtitle = "", thumbnailUrl = "")
    }

    private fun parseTwoRowItem(r: JsonObject): BrowseItem? {
        val title = r.obj("title")?.runsText() ?: return null
        val subtitle = r.obj("subtitle")?.runsText().orEmpty()
        val thumb = r.obj("thumbnailRenderer")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()
        val nav = r.obj("navigationEndpoint")
        val watch = nav?.obj("watchEndpoint")
        val browse = nav?.obj("browseEndpoint")

        if (watch != null) {
            val videoId = watch.str("videoId") ?: return null
            val videoType = watch.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
            val isVideo = videoType == "MUSIC_VIDEO_TYPE_OMV" || videoType == "MUSIC_VIDEO_TYPE_UGC"
            val artists = extractArtistsFromRuns(r.obj("subtitle")?.arr("runs"))
            val track = Track(
                id = videoId,
                title = title,
                artists = artists.map { it.first },
                artistIds = artists.mapNotNull { it.second },
                thumbnailUrl = thumb,
                isVideo = isVideo,
                subtitleText = subtitle,
            )
            return if (isVideo) BrowseItem.VideoItem(track) else BrowseItem.SongItem(track)
        }

        val browseId = browse?.str("browseId") ?: return null
        val pageType = browse.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

        return when {
            pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPRE") -> BrowseItem.AlbumItem(
                id = browseId,
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumb,
            )
            pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> BrowseItem.ArtistItem(
                id = browseId,
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumb,
            )
            else -> BrowseItem.PlaylistItem(
                id = browseId,
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumb,
            )
        }
    }

    private fun parseCardShelfTopResult(card: JsonObject): BrowseItem? {
        val title = card.obj("title")?.runsText() ?: return null
        val subtitle = card.obj("subtitle")?.runsText().orEmpty()
        val thumb = card.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb().orEmpty()
        val nav = card.obj("onTap")
        val watch = nav?.obj("watchEndpoint")
        val browse = nav?.obj("browseEndpoint")
        if (watch != null) {
            val videoId = watch.str("videoId") ?: return null
            val artists = extractArtistsFromRuns(card.obj("subtitle")?.arr("runs"))
            return BrowseItem.SongItem(
                Track(
                    id = videoId,
                    title = title,
                    artists = artists.map { it.first },
                    artistIds = artists.mapNotNull { it.second },
                    thumbnailUrl = thumb,
                    subtitleText = subtitle,
                )
            )
        }
        val browseId = browse?.str("browseId") ?: return null
        return when {
            browseId.startsWith("UC") -> BrowseItem.ArtistItem(browseId, title, subtitle, thumb)
            browseId.startsWith("MPRE") -> BrowseItem.AlbumItem(browseId, title, subtitle, thumb)
            else -> BrowseItem.PlaylistItem(browseId, title, subtitle, thumb)
        }
    }

    fun parseResponsiveItem(
        r: JsonObject,
        fallbackThumb: String = "",
        fallbackAlbum: String? = null,
        fallbackAlbumId: String? = null,
        fallbackArtist: String? = null,
    ): BrowseItem? {
        val cols = r.arr("flexColumns") ?: return null
        val col0Runs = cols.getOrNull(0)?.jsonObject
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.arr("runs")
        val title = col0Runs?.joinToString("") { it.jsonObject.str("text").orEmpty() }.orEmpty()
        if (title.isBlank()) return null

        val col1Runs = cols.getOrNull(1)?.jsonObject
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.arr("runs")
        val subtitle = col1Runs?.joinToString("") { it.jsonObject.str("text").orEmpty() }.orEmpty()

        val thumb = r.obj("thumbnail")?.obj("musicThumbnailRenderer")?.bestThumb()
            ?.ifBlank { fallbackThumb } ?: fallbackThumb

        val overlayWatch = r.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
            ?.obj("content")?.obj("musicPlayButtonRenderer")
            ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")
        val titleWatch = col0Runs?.firstOrNull()?.jsonObject?.obj("navigationEndpoint")?.obj("watchEndpoint")
        val navWatch = r.obj("navigationEndpoint")?.obj("watchEndpoint")
        val watch = overlayWatch ?: titleWatch ?: navWatch

        val playlistItemData = r.obj("playlistItemData")
        val videoId = watch?.str("videoId") ?: playlistItemData?.str("videoId")
        val setVideoId = playlistItemData?.str("playlistSetVideoId")

        if (!videoId.isNullOrBlank()) {
            val videoType = watch?.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
            val isVideo = videoType == "MUSIC_VIDEO_TYPE_OMV" || videoType == "MUSIC_VIDEO_TYPE_UGC"
            val artists = extractArtistsFromRuns(col1Runs).ifEmpty {
                if (!fallbackArtist.isNullOrBlank()) listOf(fallbackArtist to null) else emptyList()
            }
            val albumRun = col1Runs?.firstOrNull {
                val bId = it.jsonObject.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
                bId?.startsWith("MPRE") == true
            }?.jsonObject
            val albumName = albumRun?.str("text") ?: fallbackAlbum
            val albumId = albumRun?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId") ?: fallbackAlbumId
            val durationText = col1Runs?.lastOrNull()?.jsonObject?.str("text")
                ?: r.arr("fixedColumns")?.firstOrNull()?.jsonObject
                    ?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")?.runsText()
            val durationMs = parseDurationMs(durationText)
            val track = Track(
                id = videoId,
                title = title,
                artists = artists.map { it.first },
                artistIds = artists.mapNotNull { it.second },
                album = albumName,
                albumId = albumId,
                durationMs = durationMs,
                thumbnailUrl = thumb,
                isVideo = isVideo,
                setVideoId = setVideoId,
                subtitleText = subtitle,
            )
            return if (isVideo) BrowseItem.VideoItem(track) else BrowseItem.SongItem(track)
        }

        val browse = r.obj("navigationEndpoint")?.obj("browseEndpoint") ?: return null
        val browseId = browse.str("browseId") ?: return null
        return when {
            browseId.startsWith("UC") -> BrowseItem.ArtistItem(browseId, title, subtitle, thumb)
            browseId.startsWith("MPRE") -> BrowseItem.AlbumItem(browseId, title, subtitle, thumb)
            else -> BrowseItem.PlaylistItem(browseId, title, subtitle, thumb)
        }
    }

    private fun parsePlaylistPanelVideo(p: JsonObject, counterpartId: String?): Track? {
        val videoId = p.str("videoId") ?: return null
        val title = p.obj("title")?.runsText() ?: return null
        val runs = p.obj("longBylineText")?.arr("runs") ?: p.obj("shortBylineText")?.arr("runs")
        val artists = extractArtistsFromRuns(runs)
        val thumb = p.obj("thumbnail")?.arr("thumbnails")?.lastOrNull()?.jsonObject?.str("url").orEmpty()
        val durationMs = parseDurationMs(p.obj("lengthText")?.runsText())
        val videoType = p.obj("navigationEndpoint")?.obj("watchEndpoint")
            ?.obj("watchEndpointMusicSupportedConfigs")
            ?.obj("watchEndpointMusicConfig")?.str("musicVideoType")
        val isVideo = videoType == "MUSIC_VIDEO_TYPE_OMV" || videoType == "MUSIC_VIDEO_TYPE_UGC"
        return Track(
            id = videoId,
            title = title,
            artists = artists.map { it.first },
            artistIds = artists.mapNotNull { it.second },
            durationMs = durationMs,
            thumbnailUrl = thumb,
            counterpartVideoId = counterpartId,
            isVideo = isVideo,
            subtitleText = p.obj("shortBylineText")?.runsText(),
        )
    }

    private fun findAllPlaylistShelfItems(root: JsonObject): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val singleCol = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.jsonObject?.obj("tabRenderer")
            ?.obj("content")?.obj("sectionListRenderer")
        val twoCol = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
            ?.obj("secondaryContents")?.obj("sectionListRenderer")
        val sectionList = twoCol ?: singleCol
        sectionList?.arr("contents")?.forEach { el ->
            val obj = el.jsonObject
            obj.obj("musicPlaylistShelfRenderer")?.arr("contents")?.forEach { item ->
                item.jsonObject.obj("musicResponsiveListItemRenderer")?.let { out += it }
            }
            obj.obj("musicShelfRenderer")?.arr("contents")?.forEach { item ->
                item.jsonObject.obj("musicResponsiveListItemRenderer")?.let { out += it }
            }
        }
        return out
    }

    private val ignoredRunLabels = setOf(
        "song", "video", "single", "album", "ep", "playlist", "podcast", "episode", "artist", "live",
    )

    private fun extractArtistsFromRuns(runs: JsonArray?): List<Pair<String, String?>> {
        if (runs == null) return emptyList()
        val result = mutableListOf<Pair<String, String?>>()
        for (el in runs) {
            val obj = el.jsonObject
            val text = obj.str("text").orEmpty().trim()
            if (text.isBlank() || text == "•" || text == "," || text == "&" || text == "feat.") continue
            if (text.lowercase() in ignoredRunLabels) continue
            val browseId = obj.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            if (browseId != null && (browseId.startsWith("UC") || browseId.startsWith("FEmusic_"))) {
                result += text to browseId
            }
        }
        if (result.isEmpty()) {
            for (el in runs) {
                val text = el.jsonObject.str("text")?.trim().orEmpty()
                val lower = text.lowercase()
                if (text.isBlank() || text == "•" || text == "," || text == "&" || text == "feat.") continue
                if (lower in ignoredRunLabels || text.contains(":") || lower.contains("views") || lower.contains("plays")) continue
                result += text to null
                break
            }
        }
        return result
    }

    private fun parseDurationMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000L
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun JsonObject.bestThumb(): String =
        obj("thumbnail")?.arr("thumbnails")?.lastOrNull()?.jsonObject?.str("url").orEmpty()

    private fun JsonObject.runsText(): String =
        arr("runs")?.joinToString("") { it.jsonObject.str("text").orEmpty() }
            ?: str("simpleText").orEmpty()

    fun JsonObject.obj(key: String): JsonObject? = (this[key] as? JsonObject)
    fun JsonObject.arr(key: String): JsonArray? = (this[key] as? JsonArray)
    fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
}
