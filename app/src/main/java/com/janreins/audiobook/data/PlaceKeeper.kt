package com.janreins.audiobook.data

import android.content.Context
import androidx.core.content.edit
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.model.AudioTrack
import com.janreins.audiobook.data.model.BookProgress

/**
 * Runs after a successful library scan. Adds file names to places saved by older versions, and finds books
 * whose folder or file was renamed or moved: their id is their path, so they come back as a new book.
 */
class PlaceKeeper(context: Context) {
    private val prefs = PreferencesManager(context)
    private val libraryState = LibraryStateStore(context)
    private val snapshots = ResumeSnapshotStore(context)
    /** File sizes of every book seen, by book id. Kept apart from progress, which is rewritten every few seconds. */
    private val catalog = context.getSharedPreferences("book_files", Context.MODE_PRIVATE)

    /**
     * Returns the renamed or moved books as old id to new id. Their data is copied, never removed, so moving
     * the files back also brings the old place back.
     */
    fun update(books: List<Audiobook>, signatures: Map<String, String>): Map<String, String> {
        val snapshot = snapshots.read(deleteInvalid = false)
        books.forEach { addFileNames(it, if (snapshot?.bookId == it.id) snapshot.toBook().tracks else it.tracks) }

        val present = books.mapTo(mutableSetOf()) { it.id }
        val withData = prefs.bookIdsWithData()
        val orphans = withData.filter { it !in present && isWorthKeeping(it) }.associateWith { id ->
            catalog.getString(id, null)
                ?: snapshot?.takeIf { it.bookId == id }?.let { signature(it.tracks.map { t -> t.sizeBytes }) }.orEmpty()
        }
        val new = signatures.filterKeys { it in present && it !in withData && !catalog.contains(it) }
        val moved = match(orphans, new) { libraryState.getLastPlayedAt(it) ?: 0L }
        moved.forEach { (old, id) -> copyData(old, id) }
        if (moved.isNotEmpty()) libraryState.notifyProgressChanged()

        catalog.edit {
            signatures.forEach { (id, value) -> if (catalog.getString(id, null) != value) putString(id, value) }
            catalog.all.keys.filter { it !in present && it !in withData }.forEach { remove(it) }
            // The last book may never have been in the catalog; keep its sizes for a later scan.
            orphans.forEach { (id, value) -> if (value.isNotEmpty() && !catalog.contains(id)) putString(id, value) }
        }
        return moved
    }

    private fun isWorthKeeping(id: String) = prefs.getBookProgress(id) != BookProgress() ||
        libraryState.isFinished(id) || prefs.getBookmarks(id).isNotEmpty()

    /** [tracks] is the file order the old numbers were saved with, as far as it is known. */
    private fun addFileNames(book: Audiobook, tracks: List<AudioTrack>) {
        if (prefs.hasBookProgress(book.id) && prefs.getPlaceFile(book.id) == null) {
            val saved = prefs.getBookProgress(book.id)
            if (saved != BookProgress()) BookPlaces.refAt(tracks, saved.trackIndex)?.let { prefs.saveBookProgress(book.id, saved, it) }
        }
        val marks = prefs.getBookmarks(book.id)
        if (marks.any { it.file == null }) {
            val named = marks.map { it.copy(file = it.file ?: BookPlaces.refAt(tracks, it.trackIndex)) }
            if (named != marks) prefs.saveBookmarks(book.id, named)
        }
    }

    private fun copyData(old: String, id: String) {
        if (prefs.hasBookProgress(old)) prefs.saveBookProgress(id, prefs.getBookProgress(old), prefs.getPlaceFile(old))
        val marks = prefs.getBookmarks(old)
        if (marks.isNotEmpty()) prefs.saveBookmarks(id, marks.map { it.copy(audiobookId = id) })
        libraryState.getLastPlayedAt(old)?.let { libraryState.setLastPlayedAt(id, it) }
        if (libraryState.isFinished(old)) libraryState.setFinished(id, true)
        if (prefs.getLastPlayedBookId() == old) prefs.saveLastPlayedBookId(id)
    }

    companion object {
        fun signatures(books: List<Audiobook>): Map<String, String> =
            books.associate { book -> book.id to signature(book.tracks.map { it.sizeBytes }) }

        /** The sizes of all files, in any order; empty when a size is unknown, which never matches. */
        fun signature(sizes: List<Long>): String =
            if (sizes.isEmpty() || sizes.any { it <= 0L }) "" else sizes.sorted().joinToString(",")

        /**
         * A new book is a missing one under another name when every file has the same size. With two new
         * copies there is no telling which is the moved one, so neither is picked. If the same files were
         * missing under several old names, the one played last wins.
         */
        fun match(orphans: Map<String, String>, new: Map<String, String>, lastPlayedAt: (String) -> Long): Map<String, String> {
            val bySignature = new.entries.filter { it.value.isNotEmpty() }.groupBy({ it.value }, { it.key })
            return orphans.keys.groupBy { orphans.getValue(it) }.mapNotNull { (signature, ids) ->
                bySignature[signature]?.singleOrNull()?.let { id -> ids.maxBy(lastPlayedAt) to id }
            }.toMap()
        }
    }
}
