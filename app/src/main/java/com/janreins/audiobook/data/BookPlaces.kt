package com.janreins.audiobook.data

import com.janreins.audiobook.data.model.AudioTrack
import com.janreins.audiobook.data.model.BookProgress
import com.janreins.audiobook.data.model.Bookmark
import com.janreins.audiobook.data.model.TrackRef

/**
 * Saved places are a file number plus a time. The number alone points at the wrong file once files are
 * added, removed or renamed, so the file itself ([TrackRef]) is saved too and looked up again on every read.
 * Places saved by older versions have no [TrackRef] and keep their number until [PlaceKeeper] adds one.
 */
object BookPlaces {
    fun refAt(tracks: List<AudioTrack>, index: Int): TrackRef? =
        tracks.getOrNull(index)?.let { TrackRef(it.fileName, it.sizeBytes, tracks.size) }

    /** Where [ref] is now: by name, else as a renamed file. Null when it is gone. */
    fun indexOf(ref: TrackRef, savedIndex: Int, tracks: List<AudioTrack>): Int? {
        val inPlace = tracks.getOrNull(savedIndex)
        if (inPlace?.fileName == ref.name) return savedIndex
        tracks.indexOfFirst { it.fileName == ref.name }.takeIf { it >= 0 }?.let { return it }
        // As many files as before, and the same size in the same spot: renamed. Books split into equal parts
        // have many files of one size, so this comes before looking for the size anywhere else.
        val sameCount = inPlace != null && ref.fileCount == tracks.size
        if (sameCount && ref.sizeBytes > 0L && inPlace?.sizeBytes == ref.sizeBytes) return savedIndex
        if (ref.sizeBytes > 0L) {
            tracks.indices.filter { tracks[it].sizeBytes == ref.sizeBytes }.singleOrNull()?.let { return it }
        }
        // Renamed by a tag editor, which also changes the size a little.
        return if (sameCount) savedIndex else null
    }

    /** [saved] with today's file number, or unchanged when its file is unknown or gone. */
    fun reindex(saved: BookProgress, ref: TrackRef?, tracks: List<AudioTrack>): BookProgress =
        ref?.let { indexOf(it, saved.trackIndex, tracks) }?.let { saved.copy(trackIndex = it) } ?: saved

    /** The place to resume from. If its file was removed, that is the start of the file that came after it. */
    fun progress(saved: BookProgress, ref: TrackRef?, tracks: List<AudioTrack>): BookProgress {
        if (ref == null || tracks.isEmpty()) return saved
        if (indexOf(ref, saved.trackIndex, tracks) != null) return reindex(saved, ref, tracks)
        val next = tracks.indexOfFirst { NaturalStringComparator.compare(it.fileName, ref.name) > 0 }
        return BookProgress(if (next >= 0) next else tracks.lastIndex, 0L)
    }

    /** Bookmarks with today's file numbers, in book order. */
    fun bookmarks(saved: List<Bookmark>, tracks: List<AudioTrack>): List<Bookmark> = saved.map { mark ->
        mark.file?.let { indexOf(it, mark.trackIndex, tracks) }?.let { mark.copy(trackIndex = it) } ?: mark
    }.sortedWith(compareBy<Bookmark> { it.trackIndex }.thenBy { it.positionMs })

    /** True when the bookmark's file is no longer in the book, so it has nowhere to jump to. */
    fun isMissing(mark: Bookmark, tracks: List<AudioTrack>): Boolean =
        tracks.isNotEmpty() && mark.file != null && indexOf(mark.file, mark.trackIndex, tracks) == null
}
