/**
 * Metrolist Telegram source (experimental)
 * Licensed under GPL-3.0
 */

package com.metrolist.music.telegram

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

/** The downloadable file behind a Telegram message (audio message or plain document). */
internal fun telegramFileOf(msg: TdApi.Message): TdApi.File? =
    when (val c = msg.content) {
        is TdApi.MessageAudio -> c.audio.audio
        is TdApi.MessageDocument -> c.document.document
        else -> null
    }

/** Lets a song that is starting go first: scanning pauses for a few seconds so they do not fight for the connection. */
object TelegramPlayback {
    @Volatile
    private var until = 0L

    fun markStarting() {
        until = System.currentTimeMillis() + 6000
    }

    @Volatile
    private var lastRead = 0L

    /** The player calls this while it reads a Vault song. */
    fun markReading() {
        lastRead = System.currentTimeMillis()
    }

    /** Background work calls this before each item: it waits while a song starts and slows down while one plays. */
    fun pace() {
        waitWhileStarting()
        if (System.currentTimeMillis() - lastRead < 15_000) Thread.sleep(1500)
    }

    /** True when an error means the song's message no longer exists in the channel. */
    fun looksDeleted(error: Throwable?): Boolean {
        var t = error
        var depth = 0
        while (t != null && depth < 6) {
            val m = t.message ?: ""
            if (m.contains("error 404") || m.contains("Message not found", ignoreCase = true) || m.contains("MESSAGE_ID_INVALID")) return true
            t = t.cause
            depth++
        }
        return false
    }

    /** Logs how long a song took to start, and shows a short message when it was slow so the owner can report it. */
    fun report(songKey: String, resolveMs: Long, flacMs: Long, firstDataMs: Long, totalMs: Long) {
        val st = TelegramSync.state.value
        val scanning = st is TelegramSync.State.Scanning || st is TelegramSync.State.Indexing
        val link = TelegramClient.connection.value
        android.util.Log.i("GramtonePlay", "start $songKey total=${totalMs}ms resolve=${resolveMs}ms flacPatch=${flacMs}ms firstData=${firstDataMs}ms scanning=$scanning connection=$link")
        if (totalMs >= 2500) {
            TelegramClient.toast("Slow start ${totalMs / 100 / 10.0} s: resolve $resolveMs ms, flac $flacMs ms, data $firstDataMs ms, scan ${if (scanning) "on" else "off"}, $link")
        }
    }

    fun waitWhileStarting() {
        var waited = 0
        while (System.currentTimeMillis() < until && waited < 6000) {
            Thread.sleep(100)
            waited += 100
        }
    }
}

/** File ids that are playing right now, so background cleanup never deletes them mid-song. */
object TelegramActiveFiles {
    val ids: MutableSet<Int> = ConcurrentHashMap.newKeySet()
}

/** Keeps the next songs of the queue on the phone so playback never waits on the network. */
object TelegramPrefetcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileIds = ConcurrentHashMap<String, Int>()
    private const val AHEAD = 2

    /** Call when the player moves to a new song. [isDownloaded] tells which songs are already saved offline. */
    fun onTransition(player: Player, isDownloaded: (String) -> Boolean) {
        val count = player.mediaItemCount
        if (count == 0) return
        val cur = player.currentMediaItemIndex
        val ids = (cur + 1..minOf(cur + AHEAD, count - 1))
            .map { player.getMediaItemAt(it).mediaId }
            .filter { TelegramUri.isTelegramId(it) }
        if (ids.isEmpty()) return
        scope.launch {
            delay(4000) // let the song that is starting get the connection first
            ids.forEachIndexed { n, id ->
                if (!runCatching { isDownloaded(id) }.getOrDefault(false)) prefetch(id, if (n == 0) 20 else 10)
            }
            TelegramClient.trimCache()
        }
    }

    private fun prefetch(id: String, priority: Int) {
        if (TelegramClient.auth.value != TelegramClient.AuthState.READY) return
        try {
            val uri = TelegramUri.uriForSongId(id)
            val chatId = uri.host!!.toLong()
            val messageId = uri.pathSegments[0].toLong()
            val fileId = fileIds.getOrPut(id) {
                telegramFileOf(TelegramClient.call(TdApi.GetMessage(chatId, messageId)))!!.id
            }
            TelegramClient.call(TdApi.DownloadFile(fileId, priority, 0, 0, false))
        } catch (e: Exception) {
            // prefetch is best effort
        }
    }
}
