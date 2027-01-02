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
package com.music.spotui.play

import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.music.spotui.data.api.LibraryShortcuts
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalSong
import com.music.spotui.modes.AppModes
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackSettingsUi
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.widget.WidgetArt
import dagger.hilt.android.EntryPointAccessors
import java.text.Normalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The dialog in which the listener chooses a [ChosenList]: Liked Songs, the library and the stations played last. */
object ListPicker {
    private const val PATIENCE = 15_000L

    @JvmStatic
    fun open(context: Context, onChosen: (ChosenList) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val rows = Rows(context)
        rows.all = listOf(ChosenList.LIKED)
        val find = EditText(context).apply {
            hint = Lang.t("Search")
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable?) {
                    rows.find(text?.toString().orEmpty())
                }
            })
        }
        val list = ListView(context).apply {
            divider = null
            adapter = rows
        }
        val side = (20 * context.resources.displayMetrics.density).toInt()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(find, LinearLayout.LayoutParams(-1, -2).apply { setMargins(side, side, side, 0) })
            // As high as a long list from the beginning, so the dialog does not jump when the library is there.
            addView(list, LinearLayout.LayoutParams(-1, context.resources.displayMetrics.heightPixels * 6 / 10, 1f))
        }
        val dialog = AppAlert.builder(context).setView(content).setOnDismissListener { scope.cancel() }.create()
        list.setOnItemClickListener { _, _, at, _ ->
            dialog.dismiss()
            onChosen(rows.shown[at])
        }
        dialog.show()
        scope.launch {
            rows.all = choices(context)
            rows.find(find.text.toString())
        }
    }

    /** Everything that can be chosen. What does not answer in time is left out. */
    internal suspend fun choices(context: Context): List<ChosenList> = coroutineScope {
        val app = context.applicationContext
        val repository = EntryPointAccessors.fromApplication(app, ChosenSongs.Songs::class.java).repository()
        val library = async { first(repository.provideLibrary()) }
        val artists = async { withContext(Dispatchers.IO) { withTimeoutOrNull(PATIENCE) { repository.provideFollowedArtists().firstOrNull(List<ArtistsModel>::isNotEmpty) }.orEmpty() } }
        val smart = async(Dispatchers.IO) { SmartPlaylists.all(app) }
        val stations = async(Dispatchers.IO) { RadioDirectory.recent(app) }
        val files = async(Dispatchers.IO) { if (AppModes.localEnabled(app)) files(LocalLibraryStore.songsForOnce(app)) else emptyList() }
        val downloads = withContext(Dispatchers.IO) { getDownloadedEntries(app).isNotEmpty() }
        listOfNotNull(ChosenList.LIKED, ChosenList(ChosenList.Kind.DOWNLOADED).takeIf { downloads }) +
            smart.await().map { ChosenList(ChosenList.Kind.PLAYLIST, it.id, it.name, cover = it.cover) } +
            library.await().mapNotNull(::of) +
            artists.await().map { ChosenList(ChosenList.Kind.ARTIST, it.id, it.name, cover = it.coverUri) } +
            stations.await().map { ChosenList(ChosenList.Kind.RADIO, RadioDirectory.queryOf(it.pluginId, it.station.id), it.station.name, cover = it.station.artworkUrl) } +
            files.await()
    }

    /** The music files as a whole and by album, artist and folder. */
    internal fun files(songs: List<LocalSong>): List<ChosenList> {
        if (songs.isEmpty()) return emptyList()
        fun cover(of: List<LocalSong>) = of.firstNotNullOfOrNull { it.albumArtUri }?.toString().orEmpty()
        val albums = songs.groupBy { it.albumId to it.album }.values.map { album ->
            val artist = album.groupingBy { it.artist }.eachCount().maxBy { it.value }.key
            ChosenList(ChosenList.Kind.FILES_ALBUM, name = album.first().album, artist = artist, cover = cover(album))
        }
        val artists = songs.groupBy { it.artist }.map { (name, of) -> ChosenList(ChosenList.Kind.FILES_ARTIST, name = name, cover = cover(of)) }
        val folders = songs.groupBy { it.folderPath.ifBlank { it.folderName } }
            .map { (path, of) -> ChosenList(ChosenList.Kind.FILES_FOLDER, path, of.first().folderName, cover = cover(of)) }
        return listOf(ChosenList(ChosenList.Kind.FILES, cover = cover(songs))) +
            listOf(albums, artists, folders).flatMap { lists -> lists.sortedBy { plain(it.name) } }
    }

    private suspend fun <T> first(flow: Flow<Response<List<T>>>): List<T> = withContext(Dispatchers.IO) {
        runCatching {
            withTimeoutOrNull(PATIENCE) { (flow.firstOrNull { it is Response.Success && it.data.isNotEmpty() } as? Response.Success)?.data }
        }.getOrNull().orEmpty()
    }

    internal fun of(entry: LibraryEntry): ChosenList? = when {
        // The shortcuts of the Library have their own kinds.
        entry.name.isBlank() || LibraryShortcuts.entries().any { it.spotifyId == entry.spotifyId } -> null
        entry.isPlaylist -> if (entry.spotifyId.isBlank()) null else ChosenList(ChosenList.Kind.PLAYLIST, entry.spotifyId, entry.name, cover = entry.coverUri)
        else -> ChosenList(ChosenList.Kind.ALBUM, entry.spotifyId, entry.name, entry.firstArtist.ifBlank { entry.artists }, entry.coverUri)
    }

    /** The name of [list] as it is shown. */
    @JvmStatic
    fun title(list: ChosenList): String = when (list.kind) {
        ChosenList.Kind.LIKED -> Lang.t("Liked Songs")
        ChosenList.Kind.DOWNLOADED -> Lang.t("Downloaded")
        ChosenList.Kind.FILES -> Lang.t("On this phone")
        else -> Lang.name(list.name)
    }

    @JvmStatic
    fun kind(list: ChosenList): String = when (list.kind) {
        ChosenList.Kind.LIKED, ChosenList.Kind.DOWNLOADED, ChosenList.Kind.FILES -> ""
        ChosenList.Kind.PLAYLIST -> Lang.t(if (SmartPlaylists.isSmart(list.id)) "Smart playlist" else "Playlist")
        ChosenList.Kind.ALBUM, ChosenList.Kind.FILES_ALBUM -> listOf(Lang.t("Album"), Lang.name(list.artist)).filter(String::isNotBlank).joinToString(" · ")
        ChosenList.Kind.ARTIST, ChosenList.Kind.FILES_ARTIST -> Lang.t("Artist")
        ChosenList.Kind.FILES_FOLDER -> Lang.t("Folder")
        ChosenList.Kind.RADIO -> Lang.t("Radio")
    }

    private val MARKS = Regex("\\p{M}+")

    /** [text] without accents and capitals, for finding. */
    internal fun plain(text: String): String = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

    private class Rows(private val context: Context) : BaseAdapter() {
        var all: List<ChosenList> = emptyList()
            set(value) {
                field = value
                shown = value
                notifyDataSetChanged()
            }
        var shown: List<ChosenList> = emptyList()
            private set

        fun find(text: String) {
            val wanted = plain(text.trim())
            shown = if (wanted.isEmpty()) all else all.filter { wanted in plain(title(it)) || wanted in plain(it.artist) }
            notifyDataSetChanged()
        }

        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? Row ?: Row(context)
            row.show(shown[position])
            return row
        }
    }

    private class Row(context: Context) : LinearLayout(context) {
        private val cover = ImageView(context)
        private val name = label(16f, ZiroTextPrimary.toArgb())
        private val kind = label(13f, ZiroTextSecondary.toArgb())

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(20), dp(6), dp(20), dp(6))
            addView(cover, LayoutParams(dp(44), dp(44)))
            val texts = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(name)
                addView(kind)
            }
            addView(texts, LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        }

        fun show(list: ChosenList) {
            name.text = title(list)
            kind.text = kind(list)
            kind.visibility = if (kind.text.isEmpty()) View.GONE else View.VISIBLE
            if (list.kind == ChosenList.Kind.LIKED) {
                CoverLoader.clear(cover)
                cover.setImageBitmap(WidgetArt.likedTile(context, dp(44), 0f))
            } else {
                cover.setBackgroundColor(ZiroTextSecondary.copy(alpha = 0.15f).toArgb())
                CoverLoader.load(cover, list.cover, dp(44))
            }
        }

        private fun label(size: Float, color: Int) = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            typeface = PlaybackSettingsUi.font(context, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    }
}
