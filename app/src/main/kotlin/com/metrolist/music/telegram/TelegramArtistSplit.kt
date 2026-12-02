/**
 * Gramtone (Metrolist fork) - Telegram source
 * Licensed under GPL-3.0
 */

package com.metrolist.music.telegram

/**
 * Turns an artist tag into separate artists.
 *
 * Only ";" and " / " (a slash with spaces around it) separate ("Kanye West; Travis Scott" is two artists). Anything else is part of the name, so
 * "Kanye West & Travis Scott" is its own, single artist and stays separate from the two above.
 */
object ArtistSplit {
    private val slash = Regex("""\s+/\s+""")

    fun split(raw: String): List<String> =
        raw.split(';', '\u0000')
            .flatMap { slash.split(it) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
}
