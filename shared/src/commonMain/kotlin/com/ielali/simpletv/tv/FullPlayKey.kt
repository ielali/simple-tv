package com.ielali.simpletv.tv

/**
 * What Full mode asks its players for, as one key (M7b slice 4): the same key twice in a row is the
 * same request, so the channel carries on. A stream moves from Home's window to full screen as it
 * is. A film or series channel (M5 Q9) and a YouTube channel show their tile in the window and play
 * only full screen, so full screen asks for them anew: OK on the tile is never taken for the window.
 */
object FullPlayKey {
    fun of(channel: LiveChannel, full: Boolean): String = when {
        full && channel.queue -> "queue:${channel.key}"
        full && channel.youtube -> "youtube:${channel.key}"
        else -> channel.key
    }
}
