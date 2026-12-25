package com.janreins.audiobook.data.model

import android.net.Uri

/**
 * Represents an audiobook and its ordered audio tracks on the device's storage.
 *
 * @param id Root-independent file or folder document identifier
 * @param uri The first track content URI
 * @param title Clean, user-friendly title (file name without extension, or embedded tag)
 * @param fileName Original file name including extension
 * @param durationMs Total duration of the book in milliseconds (0 if unknown)
 * @param sizeBytes File size in bytes for helpful file size display
 * @param formattedDuration Human-readable duration string (e.g., "1h 24m" or "45:12")
 */
data class Audiobook(
    val id: String,
    val uri: Uri,
    val title: String,
    val fileName: String,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val formattedDuration: String = "",
    val tracks: List<AudioTrack> = emptyList(),
    val coverUri: Uri? = null,
    val coverKey: String? = null,
    val lastModified: Long = 0L
) {
    val trackCount get() = tracks.size.coerceAtLeast(1)
}

/**
 * A user-created bookmark marking a specific timestamp in an audiobook.
 *
 * @param id Unique identifier for the bookmark
 * @param audiobookId The ID of the book this bookmark belongs to
 * @param positionMs Position in milliseconds where the bookmark was saved
 * @param title User-provided or auto-generated name (e.g. "Chapter 3", "Interesting clue")
 * @param createdAt Epoch timestamp when this bookmark was created
 * @param file The file it is in, so it stays right when files are added or renamed (null in older data)
 */
data class Bookmark(
    val id: String,
    val audiobookId: String,
    val positionMs: Long,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val trackIndex: Int = 0,
    val file: TrackRef? = null
)

/**
 * Available sleep timer intervals.
 */
enum class SleepTimerOption(val minutes: Int, val label: String) {
    OFF(0, "Off"),
    MIN_5(5, "5 min"),
    MIN_10(10, "10 min"),
    MIN_15(15, "15 min"),
    MIN_30(30, "30 min"),
    MIN_45(45, "45 min"),
    MIN_60(60, "60 min"),
    MIN_90(90, "90 min"),
    END_OF_CHAPTER(0, "End of chapter"),
    END_OF_TRACK(0, "End of track");

    /** Stops at a place in the book instead of after a number of minutes. */
    val stopsAtPlace: Boolean get() = this == END_OF_CHAPTER || this == END_OF_TRACK
}
