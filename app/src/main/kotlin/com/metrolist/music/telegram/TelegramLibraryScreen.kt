/**
 * Metrolist Telegram source (experimental)
 * Licensed under GPL-3.0
 */

@file:OptIn(ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package com.metrolist.music.telegram

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import com.metrolist.music.LocalDatabase
import com.metrolist.music.utils.rememberPreference
import com.metrolist.music.constants.CropAlbumArtKey
import com.metrolist.music.LocalDownloadUtil
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.playback.ExoDownloadService
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.playback.queues.ListQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File

internal fun fmt(sec: Int): String = if (sec <= 0) "" else "%d:%02d".format(sec / 60, sec % 60)

internal fun buildAlbums(tracks: List<TgTrack>): List<TgAlbum> =
    tracks.filter { it.album.isNotBlank() }.groupBy { it.albumKey }.map { (key, list) ->
        val sorted = list.sortedWith(compareBy({ it.discNo }, { it.trackNo }, { it.title.lowercase() }))
        TgAlbum(
            key = key,
            title = sorted.first().displayAlbum,
            artist = sorted.first().albumArtistList.joinToString(", ").ifBlank { sorted.first().displayArtist },
            year = sorted.maxOf { it.year },
            coverPath = sorted.firstNotNullOfOrNull { it.coverPath },
            tracks = sorted,
        )
    }.sortedBy { it.title.lowercase() }

internal fun artistsOf(t: TgTrack): List<String> = t.artistNames

internal fun buildArtists(tracks: List<TgTrack>): List<TgArtist> =
    tracks.flatMap { t -> artistsOf(t).map { name -> name to t } }
        .groupBy({ it.first }, { it.second })
        .map { (name, list) ->
            TgArtist(
                name = name,
                albums = list.filter { it.album.isNotBlank() }.map { it.albumKey }.distinct().size,
                tracks = list.size,
                coverPath = list.firstNotNullOfOrNull { it.coverPath },
            )
        }.sortedBy { it.name.lowercase() }

@Composable
fun TelegramLibraryScreen(onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("tg_poc", Context.MODE_PRIVATE) }
    LaunchedEffect(Unit) {
        TelegramCatalog.init(context)
        TelegramClient.autoStart(context)
    }
    val auth by TelegramClient.auth.collectAsState()
    var chatId by remember { mutableStateOf(prefs.getLong("chat_id", 0L)) }

    when {
        auth != TelegramClient.AuthState.READY -> VaultConnect(prefs)
        chatId == 0L -> TgChannelPicker(onBack) { id, title ->
            prefs.edit().putLong("chat_id", id).putString("chat_title", title).apply()
            TelegramCatalog.clear()
            chatId = id
        }
        else -> TgLibrary(
            chatId = chatId,
            onBack = onBack,
            onChangeChannel = {
                TelegramSync.stop()
                prefs.edit().remove("chat_id").apply()
                chatId = 0L
            },
        )
    }
}

@Composable
private fun TgChannelPicker(onBack: (() -> Unit)?, onPicked: (Long, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf<List<TdApi.Chat>>(emptyList()) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        status = "Loading chats..."
        chats = withContext(Dispatchers.IO) {
            runCatching { TelegramClient.listChats() }.getOrElse { status = it.message ?: "Error"; emptyList() }
        }
        if (chats.isNotEmpty()) status = ""
    }

    LazyColumn(contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues()) {
        item {
            Column(Modifier.padding(16.dp)) {
                if (onBack != null) TextButton(onClick = onBack) { Text("< Back to Vault") }
                Text("Pick Your Channel", style = MaterialTheme.typography.titleLarge)
                if (status.isNotEmpty()) Text(status)
            }
        }
        items(chats, key = { it.id }) { c ->
            Text(
                c.title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable { scope.launch { onPicked(c.id, c.title) } }.padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    }
}

@Composable
internal fun TgCover(path: String?, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(8.dp)
    val (cropCovers, _) = rememberPreference(CropAlbumArtKey, defaultValue = false)
    if (path != null) {
        AsyncImage(
            model = File(path),
            contentDescription = null,
            contentScale = if (cropCovers) ContentScale.Crop else ContentScale.Fit,
            modifier = modifier.size(size).clip(shape),
        )
    } else {
        Box(modifier.size(size).clip(shape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.library_music_outlined), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal const val SORT_ADDED = 0
internal const val SORT_NAME = 1
internal const val SORT_ARTIST = 2
internal const val SORT_YEAR = 3
internal const val SORT_PLAYS = 4

@Composable
private fun TgLibrary(chatId: Long, onBack: (() -> Unit)?, onChangeChannel: () -> Unit) {
    val context = LocalContext.current
    val tracks by TelegramCatalog.tracks.collectAsState()
    val sync by TelegramSync.state.collectAsState()
    val playerConnection = LocalPlayerConnection.current
    val database = LocalDatabase.current
    val playCounts by database.playCounts().collectAsState(initial = emptyList())
    val plays = remember(playCounts) { playCounts.associate { it.songId to it.plays } }
    var tab by rememberSaveable { mutableStateOf(0) } // 0 tracks, 1 projects, 2 artists
    val (cropCovers, _) = rememberPreference(CropAlbumArtKey, defaultValue = false)
    var sortKey by rememberSaveable { mutableStateOf(SORT_ADDED) }
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var artistFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var showEdit by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val requestedArtist by VaultNav.openArtist.collectAsState()
    LaunchedEffect(requestedArtist) {
        val name = requestedArtist
        if (name != null) {
            artistFilter = name
            tab = 0
            openAlbum = null
            VaultNav.openArtist.value = null
        }
    }

    LaunchedEffect(chatId) {
        TelegramCatalog.init(context)
        // scanning a big channel takes a while, so don't rescan every time the screen opens;
        // new uploads come in with the sync button or after 15 minutes
        val prefs = context.getSharedPreferences("tg_poc", Context.MODE_PRIVATE)
        val stale = System.currentTimeMillis() - prefs.getLong("last_sync", 0L) > 15 * 60_000L
        if (stale || TelegramCatalog.tracks.value.isEmpty() || TelegramCatalog.hasUnindexed()) {
            prefs.edit().putLong("last_sync", System.currentTimeMillis()).apply()
            TelegramSync.start(context, chatId)
        }
    }
    BackHandler(enabled = openAlbum != null) { openAlbum = null }

    if (showEdit) {
        TgEditDialog(
            count = selected.size,
            single = tracks.firstOrNull { it.id in selected }.takeIf { selected.size == 1 },
            onDismiss = { showEdit = false },
            onSave = { title, artist, album, year, trackNo ->
                val ids = selected
                showEdit = false
                selected = emptySet()
                selectMode = false
                scope.launch(Dispatchers.IO) {
                    TelegramCatalog.tracks.value.filter { it.id in ids }.forEach { t ->
                        TelegramCatalog.update(
                            t.copy(
                                title = if (title.isNotBlank()) title else t.title,
                                artist = if (artist.isNotBlank()) artist else t.artist,
                                albumArtist = if (artist.isNotBlank()) artist else t.albumArtist,
                                album = if (album.isNotBlank()) album else t.album,
                                year = year ?: t.year,
                                trackNo = trackNo ?: t.trackNo,
                                indexed = true,
                            ),
                        )
                    }
                    TelegramCatalog.refresh()
                }
            },
        )
    }

    val albums = remember(tracks) { buildAlbums(tracks) }
    val artists = remember(tracks) { buildArtists(tracks) }
    val q = query.trim().lowercase()

    fun play(list: List<TgTrack>, index: Int, title: String) {
        if (list.isEmpty()) return
        playerConnection?.playQueue(ListQueue(title = title, items = list.map { it.toMediaItem() }, startIndex = index))
    }

    val countText = when (tab) {
        0 -> "${tracks.size} tracks"
        1 -> "${albums.size} projects"
        else -> "${artists.size} artists"
    }

    val header: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { pad ->
        TgHeader(
            horizontalPad = pad,
            tab = tab,
            onTab = { tab = it; openAlbum = null },
            sortKey = sortKey,
            onSort = { sortKey = it },
            countText = countText,
            searchOpen = searchOpen,
            onToggleSearch = { searchOpen = !searchOpen; if (!searchOpen) query = "" },
            query = query,
            onQuery = { query = it },
            artistFilter = artistFilter,
            onClearArtist = { artistFilter = null },
            sync = sync,
            selectMode = selectMode,
            selectedCount = selected.size,
            onToggleSelect = { selectMode = !selectMode; if (!selectMode) selected = emptySet() },
            onEditSelected = { if (selected.isNotEmpty()) showEdit = true },
            onSelectAll = { selected = tracks.map { it.id }.toSet() },
            onBack = onBack,
            onSync = { TelegramSync.start(context, chatId) },
            onChangeChannel = onChangeChannel,
            onStop = { TelegramSync.stop() },
        )
    }

    val album = openAlbum?.let { key -> albums.firstOrNull { it.key == key } }
    if (album != null) {
        TgAlbumDetail(album, onClose = { openAlbum = null }, onPlay = { i -> play(album.tracks, i, album.title) }, onShuffle = { play(album.tracks.shuffled(), 0, album.title) })
        return
    }

    when (tab) {
        0 -> {
            val list = remember(tracks, q, artistFilter, sortKey, plays) {
                val base = tracks.filter { q.isEmpty() || it.title.lowercase().contains(q) || it.displayArtist.lowercase().contains(q) || it.displayAlbum.lowercase().contains(q) }
                    .filter { artistFilter == null || artistsOf(it).any { n -> n == artistFilter } }
                when (sortKey) {
                    SORT_NAME -> base.sortedBy { it.title.lowercase() }
                    SORT_ARTIST -> base.sortedWith(compareBy<TgTrack>({ it.displayArtist.lowercase() }, { it.displayAlbum.lowercase() }, { it.discNo }, { it.trackNo }))
                    SORT_YEAR -> base.sortedWith(compareByDescending<TgTrack> { it.year }.thenBy { it.title.lowercase() })
                    SORT_PLAYS -> base.sortedWith(compareByDescending<TgTrack> { plays[it.id] ?: 0 }.thenBy { it.title.lowercase() })
                    else -> base.sortedByDescending { it.messageId }
                }
            }
            LazyColumn(contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues()) {
                item { header(12.dp) }
                items(list, key = { it.id }) { t ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (selectMode) selected = if (t.id in selected) selected - t.id else selected + t.id
                            else play(list, list.indexOf(t), "Gramtone Vault")
                        }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selectMode) {
                            Checkbox(checked = t.id in selected, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                        }
                        TgCover(t.coverPath, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text("${t.displayArtist} \u2022 ${t.displayAlbum}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(fmt(t.durationSec), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TgDownloadButton(t)
                    }
                }
            }
        }
        1 -> {
            val list = remember(albums, q, artistFilter, sortKey, plays) {
                val base = albums.filter { q.isEmpty() || it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }
                    .filter { artistFilter == null || it.tracks.any { t -> artistsOf(t).any { n -> n == artistFilter } } }
                when (sortKey) {
                    SORT_NAME -> base.sortedBy { it.title.lowercase() }
                    SORT_ARTIST -> base.sortedBy { it.artist.lowercase() }
                    SORT_YEAR -> base.sortedByDescending { it.year }
                    SORT_PLAYS -> base.sortedByDescending { a -> a.tracks.sumOf { plays[it.id] ?: 0 } }
                    else -> base.sortedByDescending { a -> a.tracks.maxOf { it.messageId } }
                }
            }
            val gridInsets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = gridInsets.calculateTopPadding(),
                    bottom = gridInsets.calculateBottomPadding(),
                ),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) { header(0.dp) }
                gridItems(list, key = { it.key }) { a ->
                    Column(Modifier.clickable { openAlbum = a.key }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                            if (a.coverPath != null) {
                                AsyncImage(model = File(a.coverPath), contentDescription = null, contentScale = if (cropCovers) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)))
                            } else {
                                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.library_music_outlined), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(a.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" \u2022 "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        else -> {
            val byArtist = remember(tracks) {
                tracks.flatMap { t -> artistsOf(t).map { name -> name to t } }.groupBy({ it.first }, { it.second })
            }
            val list = remember(artists, q, sortKey, plays, byArtist) {
                val base = artists.filter { q.isEmpty() || it.name.lowercase().contains(q) }
                when (sortKey) {
                    SORT_PLAYS -> base.sortedByDescending { a -> (byArtist[a.name] ?: emptyList()).sumOf { plays[it.id] ?: 0 } }
                    SORT_ADDED -> base.sortedByDescending { a -> (byArtist[a.name] ?: emptyList()).maxOfOrNull { it.messageId } ?: 0L }
                    else -> base
                }
            }
            LazyColumn(contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues()) {
                item { header(12.dp) }
                items(list, key = { it.name }) { a ->
                    Row(
                        Modifier.fillMaxWidth().clickable { artistFilter = a.name; tab = 0 }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TgArtistAvatar(a.name, a.coverPath, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text(if (a.albums > 0) "${a.albums} projects \u2022 ${a.tracks} tracks" else "${a.tracks} tracks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TgHeader(
    tab: Int,
    onTab: (Int) -> Unit,
    sortKey: Int,
    onSort: (Int) -> Unit,
    countText: String,
    searchOpen: Boolean,
    onToggleSearch: () -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    artistFilter: String?,
    onClearArtist: () -> Unit,
    sync: TelegramSync.State,
    selectMode: Boolean,
    selectedCount: Int,
    onToggleSelect: () -> Unit,
    onEditSelected: () -> Unit,
    onSelectAll: () -> Unit,
    onBack: (() -> Unit)?,
    onSync: () -> Unit,
    onChangeChannel: () -> Unit,
    onStop: () -> Unit,
    horizontalPad: androidx.compose.ui.unit.Dp,
) {
    var sortMenu by remember { mutableStateOf(false) }
    val options = if (tab == 2) {
        listOf(SORT_ADDED to "Date added", SORT_NAME to "Name", SORT_PLAYS to "Plays")
    } else {
        listOf(SORT_ADDED to "Date added", SORT_NAME to "Name", SORT_ARTIST to "Artist", SORT_YEAR to "Year", SORT_PLAYS to "Plays")
    }
    val active = MaterialTheme.colorScheme.primary
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = horizontalPad)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onBack != null) {
                FilterChip(
                    selected = true,
                    onClick = onBack,
                    label = { Text("Gramtone Vault") },
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(painterResource(R.drawable.close), contentDescription = null) },
                )
            }
            listOf("Tracks", "Projects", "Artists").forEachIndexed { i, label ->
                FilterChip(selected = tab == i, onClick = { onTab(i) }, label = { Text(label) }, shape = RoundedCornerShape(16.dp))
            }
            if (artistFilter != null) {
                FilterChip(
                    selected = true,
                    onClick = onClearArtist,
                    label = { Text(artistFilter, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(painterResource(R.drawable.close), contentDescription = null) },
                )
            }
            if (selectMode) {
                FilterChip(selected = false, onClick = onSelectAll, label = { Text("All") }, shape = RoundedCornerShape(16.dp))
                FilterChip(selected = selectedCount > 0, onClick = onEditSelected, label = { Text("Edit ($selectedCount)") }, shape = RoundedCornerShape(16.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(painterResource(R.drawable.gt_sort), contentDescription = "Sort", tint = idle)
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    options.forEach { (key, label) ->
                        DropdownMenuItem(
                            text = { Text(if (key == sortKey) "\u2713  $label" else label) },
                            onClick = { onSort(key); sortMenu = false },
                        )
                    }
                }
            }
            Text(countText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            IconButton(onClick = onToggleSearch) {
                Icon(painterResource(R.drawable.search), contentDescription = "Search", tint = if (searchOpen) active else idle)
            }
            IconButton(onClick = onToggleSelect) {
                Icon(painterResource(R.drawable.select_all), contentDescription = "Select", tint = if (selectMode) active else idle)
            }
            IconButton(onClick = onSync) {
                Icon(painterResource(R.drawable.sync), contentDescription = "Sync", tint = idle)
            }
            IconButton(onClick = onChangeChannel) {
                Icon(painterResource(R.drawable.settings), contentDescription = "Change channel", tint = idle)
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Search your Gramtone Vault") },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            )
        }
        when (sync) {
            is TelegramSync.State.Scanning ->
                TgSyncRow("Loading Scanning Channel.....", "${sync.found} found", null, onStop)
            is TelegramSync.State.Indexing ->
                TgSyncRow(
                    "Reading tags and covers......",
                    "${sync.done}/${sync.total} finished",
                    if (sync.total == 0) 0f else sync.done / sync.total.toFloat(),
                    onStop,
                )
            is TelegramSync.State.Failed -> {
                Text("Sync failed: ${sync.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                TextButton(onClick = onSync) { Text("Retry") }
            }
            TelegramSync.State.Idle -> Unit
        }
    }
}

/** Slim status strip above the list: what is happening, how far along, and a small Stop button. */
@Composable
private fun TgSyncRow(title: String, detail: String, progress: Float?, onStop: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium)
                Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(
                onClick = onStop,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp),
            ) { Text("Stop", style = MaterialTheme.typography.labelMedium) }
        }
        Spacer(Modifier.height(6.dp))
        val bar = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
        if (progress == null) {
            LinearProgressIndicator(bar)
        } else {
            LinearProgressIndicator(progress = { progress }, modifier = bar)
        }
    }
}

@Composable
private fun TgAlbumDetail(album: TgAlbum, onClose: () -> Unit, onPlay: (Int) -> Unit, onShuffle: () -> Unit) {
    LazyColumn(contentPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues()) {
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                FilterChip(
                    selected = true,
                    onClick = onClose,
                    label = { Text("Projects") },
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(painterResource(R.drawable.close), contentDescription = null) },
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TgCover(album.coverPath, 120.dp)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(album.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(album.artist, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(album.year.takeIf { it > 0 }?.toString(), "${album.tracks.size} tracks").joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val context = LocalContext.current
                    val downloadUtil = LocalDownloadUtil.current
                    val downloads by downloadUtil.downloads.collectAsState()
                    val allOffline = album.tracks.all { downloads[it.id]?.state == Download.STATE_COMPLETED }
                    Button(onClick = { onPlay(0) }) { Text("Play") }
                    OutlinedButton(onClick = onShuffle) { Text("Shuffle") }
                    OutlinedButton(onClick = {
                        if (allOffline) album.tracks.forEach { removeTgDownload(context, it.id) }
                        else album.tracks.forEach { downloadUtil.download(it.toMediaMetadata()) }
                    }) { Text(if (allOffline) "Remove" else "Download") }
                }
            }
        }
        items(album.tracks.size, key = { album.tracks[it].id }) { i ->
            val t = album.tracks[i]
            val disc = maxOf(t.discNo, 1)
            val multiDisc = album.tracks.map { maxOf(it.discNo, 1) }.distinct().size > 1
            if (multiDisc && (i == 0 || disc != maxOf(album.tracks[i - 1].discNo, 1))) {
                Text(
                    "Disc $disc",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().clickable { onPlay(i) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (t.trackNo > 0) t.trackNo.toString() else "${i + 1}", modifier = Modifier.width(28.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text(t.displayArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(fmt(t.durationSec), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TgDownloadButton(t)
            }
        }
    }
}

internal fun fmtBytes(b: Long): String =
    if (b >= 1_000_000_000L) "%.1f GB".format(b / 1_000_000_000.0) else "%d MB".format(b / 1_000_000L)

private fun removeTgDownload(context: android.content.Context, id: String) {
    DownloadService.sendRemoveDownload(context, ExoDownloadService::class.java, id, false)
}

/** Download icon using Metrolist's own downloader: tap to download, ring while downloading, check when saved. */
@Composable
internal fun TgDownloadButton(t: TgTrack) {
    val context = LocalContext.current
    val downloadUtil = LocalDownloadUtil.current
    val downloads by downloadUtil.downloads.collectAsState()
    var confirmRemove by remember { mutableStateOf(false) }
    val d = downloads[t.id]
    when (d?.state) {
        Download.STATE_COMPLETED -> {
            IconButton(onClick = { confirmRemove = true }) {
                Icon(painterResource(R.drawable.done), contentDescription = "Downloaded", tint = MaterialTheme.colorScheme.primary)
            }
            if (confirmRemove) {
                AlertDialog(
                    onDismissRequest = { confirmRemove = false },
                    title = { Text("Remove download?") },
                    text = { Text(t.title) },
                    confirmButton = { TextButton(onClick = { confirmRemove = false; removeTgDownload(context, t.id) }) { Text("Remove") } },
                    dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
                )
            }
        }
        Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> {
            IconButton(onClick = { removeTgDownload(context, t.id) }) {
                val pct = d.percentDownloaded
                if (pct < 0f) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    CircularProgressIndicator(progress = { pct / 100f }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
        else -> IconButton(onClick = { downloadUtil.download(t.toMediaMetadata()) }) {
            Icon(painterResource(R.drawable.download), contentDescription = "Download")
        }
    }
}

@Composable
private fun TgEditDialog(
    count: Int,
    single: TgTrack?,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String, album: String, year: Int?, trackNo: Int?) -> Unit,
) {
    var title by remember { mutableStateOf(single?.title ?: "") }
    var artist by remember { mutableStateOf(single?.artist ?: "") }
    var album by remember { mutableStateOf(single?.album ?: "") }
    var year by remember { mutableStateOf(single?.year?.takeIf { it > 0 }?.toString() ?: "") }
    var trackNo by remember { mutableStateOf(single?.trackNo?.takeIf { it > 0 }?.toString() ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Edit track" else "Edit $count tracks") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (count != 1) {
                    Text("Fill only what you want to change. Empty fields stay as they are.", style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                    OutlinedTextField(trackNo, { trackNo = it }, label = { Text("Track number") }, singleLine = true)
                }
                OutlinedTextField(artist, { artist = it }, label = { Text("Artist") }, singleLine = true)
                OutlinedTextField(album, { album = it }, label = { Text("Album") }, singleLine = true)
                OutlinedTextField(year, { year = it }, label = { Text("Year") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title.trim(), artist.trim(), album.trim(), year.trim().toIntOrNull(), trackNo.trim().toIntOrNull()) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
