/*
 * SPDX-FileCopyrightText: 2025 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.local.playlist

import android.content.Context
import org.schabi.newpipe.R
import org.schabi.newpipe.database.playlist.PlaylistStreamEntry
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeStreamLinkHandlerFactory
import org.schabi.newpipe.local.playlist.PlayListShareMode.JUST_URLS
import org.schabi.newpipe.local.playlist.PlayListShareMode.WITH_TITLES
import org.schabi.newpipe.local.playlist.PlayListShareMode.YOUTUBE_TEMP_PLAYLIST
import org.schabi.newpipe.offline.OfflineLibrary

fun export(
    shareMode: PlayListShareMode,
    playlist: List<PlaylistStreamEntry>,
    context: Context
): String {
    val links = playlist.mapNotNull { entry ->
        val stream = entry.streamEntity
        OfflineLibrary.externalUrl(stream.url).orElse(null)?.let { stream.title to it }
    }
    return when (shareMode) {
        WITH_TITLES -> links.joinToString(separator = "\n") { (title, url) ->
            context.getString(R.string.video_details_list_item, title, url)
        }

        JUST_URLS -> links.joinToString(separator = "\n") { it.second }

        YOUTUBE_TEMP_PLAYLIST -> exportAsYoutubeTempPlaylist(links)
    }
}

private fun exportAsYoutubeTempPlaylist(playlist: List<Pair<String, String>>): String {
    val videoIDs = playlist.asReversed().asSequence()
        .mapNotNull { getYouTubeId(it.second) }
        .take(50) // YouTube limitation: temp playlists can't have more than 50 items
        .toList()
        .asReversed()
        .joinToString(separator = ",")

    return if (videoIDs.isEmpty()) "" else "https://www.youtube.com/watch_videos?video_ids=$videoIDs"
}

private val linkHandler: YoutubeStreamLinkHandlerFactory = YoutubeStreamLinkHandlerFactory.getInstance()

/**
 * Gets the video id from a YouTube URL.
 *
 * @param url YouTube URL
 * @return the video id
 */
private fun getYouTubeId(url: String): String? {
    return runCatching { linkHandler.getId(url) }.getOrNull()
}
