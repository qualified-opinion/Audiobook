package com.janreins.audiobook.player

import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where playback was before a jump. [documentId] finds the file again if the library was refreshed since. */
data class PlaceBeforeJump(val bookId: String, val trackIndex: Int, val documentId: String?, val positionMs: Long)

/**
 * Remembers the place before a jump (seek bar, chapter, bookmark, or a chapter button on the notification or
 * headset), so a stray tap can be taken back. Ordinary skips, of a minute at most, are not jumps.
 */
class JumpUndo(private val clock: () -> Long) {
    companion object {
        const val MIN_JUMP_MS = 65_000L
        /** Jumps this close together are one search for a place: going back returns to before the first. */
        const val SAME_SEARCH_MS = 30_000L
        /** Only counted down while audio plays (see [expire]). */
        const val MAX_AGE_MS = 10 * 60_000L
        private const val START_MS = 5_000L
        private const val IGNORE_MS = 5_000L

        fun isJump(fromTrack: Int, fromMs: Long, toTrack: Int, toMs: Long) =
            fromTrack != toTrack || abs(fromMs - toMs) > MIN_JUMP_MS
    }

    private val _offer = MutableStateFlow<PlaceBeforeJump?>(null)
    val offer = _offer.asStateFlow()
    private var lastJumpAt = 0L
    private var ignored: Triple<Int, Long, Long>? = null

    /** The app itself is about to seek here (restart, undo, restore). It can be reported more than once. */
    fun ignoreSeekTo(track: Int, positionMs: Long) { ignored = Triple(track, positionMs, clock() + IGNORE_MS) }

    fun onSeek(from: PlaceBeforeJump, toTrack: Int, toMs: Long) {
        val now = clock()
        ignored?.let { (track, position, until) ->
            if (now <= until && track == toTrack && abs(position - toMs) < 1_000L) return
        }
        if (!isJump(from.trackIndex, from.positionMs, toTrack, toMs)) return
        val first = _offer.value?.takeIf { it.bookId == from.bookId && now - lastJumpAt <= SAME_SEARCH_MS } ?: from
        lastJumpAt = now
        // Nothing to undo when the old place was found again by hand, or was the very start of the book.
        _offer.value = first.takeIf {
            isJump(it.trackIndex, it.positionMs, toTrack, toMs) && (it.trackIndex > 0 || it.positionMs >= START_MS)
        }
    }

    fun expire() { if (_offer.value != null && clock() - lastJumpAt > MAX_AGE_MS) clear() }
    fun clear() { _offer.value = null }
}
