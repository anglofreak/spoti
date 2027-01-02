/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.hide.HideActions
import com.music.spotui.play.RadioSeed
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.downloads.DownloadedAlbums
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistReleasesRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice

/** What the buttons, chips, rows and menus of an album page do. The page tells it what it [shows], as a playlist page does. */
internal class AlbumActions(
    private val context: Context,
    private val navController: NavController,
    private val model: AlbumViewModel,
    private val player: PlayerViewModel,
) {
    private lateinit var album: ShownAlbum
    private lateinit var library: AlbumInLibrary
    private var savedIds: Set<Int>? = null
    private var skipUnavailable = false

    /** The songs hidden in this album are found without its id, which can still be on its way. */
    private val hideIn: String get() = HiddenSongs.ANY_ALBUM

    fun shows(album: ShownAlbum, library: AlbumInLibrary, savedIds: Set<Int>?, skipUnavailable: Boolean) {
        this.album = album
        this.library = library
        this.savedIds = savedIds
        this.skipUnavailable = skipUnavailable
    }

    /** Starts or pauses the album, as the play control of a playlist does ([PlaylistActions.play]). */
    fun play() {
        val songs = album.songs
        val current = songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) }
        if (current) model.continueList(songs)
        if (current && model.currentSongPlayingState.value) {
            model.setPlaying(false)
        } else if (current) {
            model.setPlaying(true)
        } else if (songs.isNotEmpty() && HiddenSongs.anyPlays(hideIn, songs)) {
            val hidden = HiddenSongs.hiddenIn(hideIn)
            model.updateQueue(songs)
            val first = PlaybackTransitionGuard.startIndex(songs, skipUnavailable, hidden = hidden).takeIf { it >= 0 }
                ?: songs.indexOfFirst { it.spotifyTrackId !in hidden }
            start(songs[first], first)
        }
    }

    /** Plays row [index] of the rows [shown], or the next one that can play. */
    fun playRow(shown: List<SongsModel>, index: Int) {
        val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable, HiddenSongs.hiddenIn(hideIn)) ?: return
        val picked = shown[target]
        com.music.spotui.ui.components.SongTapAsk.handle(picked) {
            model.updateQueue(shown)
            start(picked, target, picked = true)
        }
    }

    private fun start(song: SongsModel, index: Int, picked: Boolean = false) {
        model.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, album.name)
        if (picked) SongPlayer.playPicked(song.url, context) else SongPlayer.playChosen(song.url, context)
        NativePrefetch.row(song)
    }

    fun queue(song: SongsModel) = player.addToQueue(song)

    /** Adds the songs the listener checked, hidden ones too. */
    fun queueChosen(songs: List<SongsModel>) = player.addAllToQueue(songs)

    /** Adds the whole album without the songs hidden in it. */
    fun queueAll(songs: List<SongsModel>) {
        if (HiddenSongs.anyPlays(hideIn, songs)) player.addAllToQueue(HiddenSongs.without(hideIn, songs))
    }

    /** Shows [song] in the album again. */
    fun showAgain(song: SongsModel) = HideActions.show(context, hideIn, song)

    fun download() {
        DownloadedAlbums.note(context, album.id, album.songs)
        DownloadPanel.show(context, album.songs, savedIds, title = album.name)
    }

    fun toggleSaved() = library.toggle(context, album)

    fun share() {
        com.music.spotui.share.ShareSheet.openItem(
            kind = com.music.spotui.share.ShareTarget.KIND_ALBUM,
            title = album.name,
            subtitle = album.artistLine,
            coverUrl = album.cover,
            link = "https://open.spotify.com/album/${album.id}",
        )
    }

    /** Opens the previews of the songs; the album's own feed of them is only for its own order, [ordered]. */
    fun preview(ordered: Boolean) = PlaylistPreviews.open(
        navController,
        PlaylistPreviews.Request(
            album.name,
            album.songs,
            source = PlaylistPreviews.Source(SpotifyWatchFeed.ALBUM, album.id, ordered = ordered).takeIf { album.id.isNotBlank() },
        ),
    )

    fun openRadio() = player.goToRadio(RadioSeed.album(album.id, album.name)) { navController.navigate(it) }

    fun openArtist(artist: AlbumArtist) = navController.navigate(artistRoute(artist.name, artist.id))

    fun openReleasesOf(artist: AlbumArtist) = navController.navigate(artistReleasesRoute(artist.name, artist.id))

    fun openRelease(release: AlbumsModel) =
        navController.navigate(albumRoute(release.name, release.artists, release.time, release.spotifyId))

    fun showCode() = SpotifyCodeState.show("spotify:album:${album.id}", album.name, album.artistLine, album.cover)

    fun back() {
        navController.navigateUp()
    }
}
