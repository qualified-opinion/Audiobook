package com.janreins.audiobook

import android.net.Uri
import com.janreins.audiobook.data.BookPlaces
import com.janreins.audiobook.data.model.AudioTrack
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.model.BookProgress
import com.janreins.audiobook.data.model.Bookmark
import com.janreins.audiobook.player.BookmarkPlace
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookPlacesTest {
    private fun files(vararg files: Pair<String, Long>) = files.map { (name, size) ->
        AudioTrack(Uri.parse("content://books/$name"), name, name, name, 60_000, size)
    }
    private val before = files("02.mp3" to 200L, "03.mp3" to 300L, "04.mp3" to 400L)
    private val saved = BookProgress(1, 5000)
    private val ref = BookPlaces.refAt(before, 1)!!
    private fun placeIn(vararg files: Pair<String, Long>) = BookPlaces.progress(saved, ref, files(*files))

    @Test fun addedAndRemovedFilesMoveTheNumberNotThePlace() {
        assertEquals(saved, BookPlaces.progress(saved, ref, before))
        assertEquals(BookProgress(2, 5000), placeIn("01.mp3" to 100L, "02.mp3" to 200L, "03.mp3" to 300L, "04.mp3" to 400L))
        assertEquals(BookProgress(0, 5000), placeIn("03.mp3" to 300L, "04.mp3" to 400L))
    }

    @Test fun renamedFilesAreFoundBySizeOrSpot() {
        assertEquals(saved, placeIn("Part 2.mp3" to 200L, "Part 3.mp3" to 300L, "Part 4.mp3" to 400L))
        // Renamed and one added in front.
        assertEquals(BookProgress(2, 5000), placeIn("a.mp3" to 100L, "b.mp3" to 200L, "c.mp3" to 300L, "d.mp3" to 400L))
        // A tag editor renamed them all and changed every size.
        assertEquals(saved, placeIn("Part 2.mp3" to 210L, "Part 3.mp3" to 310L, "Part 4.mp3" to 410L))
        // Equal parts: the spot decides, not the first file with that size.
        val equal = files("1.mp3" to 9L, "2.mp3" to 9L, "3.mp3" to 9L)
        assertEquals(BookProgress(2, 5000), BookPlaces.progress(BookProgress(2, 5000), BookPlaces.refAt(equal, 2),
            files("x1.mp3" to 9L, "x2.mp3" to 9L, "x3.mp3" to 9L)))
    }

    @Test fun removedFileResumesAtTheOneThatFollowedIt() {
        assertEquals(BookProgress(1, 0), placeIn("02.mp3" to 200L, "04.mp3" to 400L))
        assertEquals(BookProgress(0, 0), placeIn("02.mp3" to 200L))
    }

    @Test fun placesWithoutAFileNameKeepTheirNumber() {
        assertEquals(saved, BookPlaces.progress(saved, null, files("01.mp3" to 100L)))
        assertEquals(saved, BookPlaces.progress(saved, ref, emptyList()))
    }

    @Test fun bookmarksFollowTheirFilesAndMissingOnesAreMarked() {
        val now = files("01.mp3" to 100L, "03.mp3" to 300L)
        val marks = listOf(
            Bookmark("gone", "folder:b", 10, "Gone", 1, 0, BookPlaces.refAt(before, 0)),
            Bookmark("kept", "folder:b", 20, "Kept", 2, 1, ref),
            Bookmark("old", "folder:b", 30, "Old data", 3, 0))
        val found = BookPlaces.bookmarks(marks, now)
        assertEquals(1, found.first { it.id == "kept" }.trackIndex)
        val book = Audiobook("folder:b", Uri.parse("content://books/b"), "Book", "2 files", tracks = now)
        assertTrue(BookmarkPlace.of(found.first { it.id == "gone" }, book, null).fileMissing)
        assertEquals(BookmarkPlace(60_020, "03.mp3"), BookmarkPlace.of(found.first { it.id == "kept" }, book, null))
        assertFalse(BookmarkPlace.of(found.first { it.id == "old" }, book, null).fileMissing)
    }
}
