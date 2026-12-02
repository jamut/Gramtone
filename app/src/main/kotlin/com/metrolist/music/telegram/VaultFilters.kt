/**
 * Gramtone (Metrolist fork) - Telegram source
 * Licensed under GPL-3.0
 */

package com.metrolist.music.telegram

import com.metrolist.music.db.entities.Song

/**
 * Gramtone Vault songs are saved in Metrolist's own database (so the heart, history and play counts work),
 * but the YouTube Music side must not show them. Use this on every YouTube-side list built from the database.
 */
fun List<Song>.withoutVault(): List<Song> = filterNot { TelegramUri.isTelegramId(it.id) }
