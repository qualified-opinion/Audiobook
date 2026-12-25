package com.janreins.audiobook.player

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import androidx.media3.common.Player
import androidx.media3.common.Timeline

/**
 * Sleep at the end of the chapter that is playing, also inside one long file. It follows skips and chapter
 * jumps. A chapter that ends with its file (or a book whose chapters aren't known) stops at the file's end.
 * Switching on, off and restoring after a service restart work as for "End of track": [timer] does that part.
 */
class EndOfChapterController(
    private val player: Player,
    private val chapters: (bookId: String) -> ChapterIndex?,
    private val setPauseAtEnd: (Boolean) -> Unit,
    /** Calls back when playback reaches a position in a file, until the returned function cancels it. */
    private val callAt: (trackIndex: Int, positionMs: Long, onReached: () -> Unit) -> (() -> Unit),
    store: EndOfTrackStore,
    publish: (Boolean) -> Unit,
    elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    wallTime: () -> Long = System::currentTimeMillis
) {
    companion object {
        const val EXTRA_END_OF_CHAPTER = "end_of_chapter"

        /** Where the chapter at this position ends inside its file, or null when the file's end is the stop. */
        fun endInFile(index: ChapterIndex?, trackIndex: Int, positionMs: Long): Long? {
            if (index?.navigable != true) return null
            val next = index.chapters.getOrNull(index.indexAt(trackIndex, positionMs) + 1) ?: return null
            return next.startMs.takeIf { next.trackIndex == trackIndex && it > positionMs }
        }
    }

    private var enabled = false
    private var stopAt: Pair<Int, Long>? = null
    private var cancelCall: (() -> Unit)? = null
    private val timer = EndOfTrackController(player, { enabled = it; arm() }, store, publish, elapsedRealtime, wallTime)
    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = arm()
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo,
                                             reason: Int) = arm()
    }

    init { player.addListener(listener) }

    fun setEnabled(value: Boolean) = timer.setEnabled(value)

    /** Chapters are read in the background and may arrive while the timer is already on. */
    fun chaptersChanged() = arm()

    private fun arm() {
        cancelCall?.invoke()
        cancelCall = null
        stopAt = null
        val bookId = player.currentMediaItem?.mediaId?.substringBeforeLast("#")
        if (!enabled || bookId == null) {
            setPauseAtEnd(false)
            return
        }
        val track = player.currentMediaItemIndex
        val end = endInFile(chapters(bookId), track, player.currentPosition)
        setPauseAtEnd(end == null)
        if (end == null) return
        val target = track to end
        stopAt = target
        cancelCall = callAt(track, end) {
            // A call that was already on its way when a seek moved the stop is out of date.
            if (enabled && stopAt == target) {
                player.pause()
                setEnabled(false)
            }
        }
    }

    /** Service destruction preserves the timer for a later restore. */
    fun release() {
        cancelCall?.invoke()
        cancelCall = null
        player.removeListener(listener)
        timer.release()
    }
}

/** Remembers a running end-of-chapter timer, apart from the end-of-track one. */
class EndOfChapterStore(context: Context) : EndOfTrackStore {
    private val prefs = context.getSharedPreferences("end_of_chapter_timer", Context.MODE_PRIVATE)

    override fun endOfTrackTarget(): EotTarget? = prefs.getString("book", null)?.let {
        EotTarget(it, prefs.getInt("track", 0), prefs.getLong("updated_at", -1L), prefs.getLong("wall_time", -1L))
    }

    override fun saveEndOfTrackTarget(target: EotTarget) = prefs.edit {
        putString("book", target.bookId)
        putInt("track", target.trackIndex)
        putLong("updated_at", target.updatedAtElapsedRealtimeMs)
        putLong("wall_time", target.updatedAtWallTimeMs)
    }

    override fun clearEndOfTrackTarget() = prefs.edit { clear() }
}
