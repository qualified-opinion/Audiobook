package com.janreins.audiobook

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.janreins.audiobook.data.LibraryStateStore
import com.janreins.audiobook.data.ListeningBackup
import com.janreins.audiobook.data.ListeningBackupStore
import com.janreins.audiobook.data.PlaceKeeper
import com.janreins.audiobook.data.PreferencesManager
import com.janreins.audiobook.data.ResumeSnapshotStore
import com.janreins.audiobook.data.model.AudioTrack
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.model.BookProgress
import com.janreins.audiobook.data.model.Bookmark
import com.janreins.audiobook.data.model.TrackRef
import com.janreins.audiobook.data.toResumeSnapshot
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaceKeeperTest {
    private lateinit var context: Context
    private lateinit var prefs: PreferencesManager
    private lateinit var library: LibraryStateStore

    private fun book(id: String, vararg files: Pair<String, Long>) = Audiobook(id, Uri.parse("content://x/$id"),
        id.substringAfterLast('/'), "files", tracks = files.map { (name, size) ->
            AudioTrack(Uri.parse("content://x/$id/$name"), "$id/$name", name, name, 1000L, size) })
    private val dune = book("folder:p:Books/Dune", "02.mp3" to 20L, "03.mp3" to 30L)
    private val renamed = book("folder:p:Books/Dune (1965)", "02.mp3" to 20L, "03.mp3" to 30L)
    private fun scan(vararg books: Audiobook) =
        PlaceKeeper(context).update(books.toList(), PlaceKeeper.signatures(books.toList()))

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        clear()
        prefs = PreferencesManager(context)
        library = LibraryStateStore(context)
    }
    @After fun clear() {
        listOf("audiobook_player_preferences", "book_files").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        ResumeSnapshotStore(context).clear()
    }

    @Test fun placesFromTheOldVersionAreKeptWhenFilesAreAddedLater() {
        prefs.saveBookProgress(dune.id, BookProgress(1, 700))
        prefs.addBookmark(Bookmark("m", dune.id, 100, "Clue", 1, 1))
        scan(dune) // first scan after updating the app
        val more = book(dune.id, "01.mp3" to 10L, "02.mp3" to 20L, "03.mp3" to 30L)
        scan(more)
        assertEquals(BookProgress(2, 700), prefs.getPlace(dune.id, more.tracks))
        assertEquals("03.mp3", prefs.getBookmarks(dune.id).single().file?.name)
    }

    @Test fun oldPlaceUsesTheFileOrderItWasSavedWith() {
        // Files were added before the first scan of the new version; the last book's old order is on disk.
        prefs.saveBookProgress(dune.id, BookProgress(1, 700))
        ResumeSnapshotStore(context).write(dune.toResumeSnapshot("content://tree"))
        val more = book(dune.id, "01.mp3" to 10L, "02.mp3" to 20L, "03.mp3" to 30L)
        scan(more)
        assertEquals(BookProgress(2, 700), prefs.getPlace(dune.id, more.tracks))
    }

    @Test fun aScanChangesNothingForBooksAtTheStart() {
        prefs.saveBookProgress(dune.id, BookProgress())
        val raw = context.getSharedPreferences("audiobook_player_preferences", Context.MODE_PRIVATE)
        val before = raw.all.toMap()
        scan(dune)
        assertEquals(before, raw.all)
    }

    @Test fun renamedFolderKeepsEverythingAndTheOldDataStays() {
        scan(dune)
        prefs.savePlace(dune, BookProgress(1, 700))
        prefs.addBookmark(Bookmark("m", dune.id, 100, "Clue", 1, 1, TrackRef("03.mp3", 30L, 2)))
        library.setLastPlayedAt(dune.id, 55L)
        library.setFinished(dune.id, true)
        prefs.saveLastPlayedBookId(dune.id)

        assertEquals(mapOf(dune.id to renamed.id), scan(renamed))

        assertEquals(BookProgress(1, 700), prefs.getPlace(renamed.id, renamed.tracks))
        assertEquals(renamed.id, prefs.getBookmarks(renamed.id).single().audiobookId)
        assertEquals(55L, library.getLastPlayedAt(renamed.id))
        assertTrue(library.isFinished(renamed.id))
        assertEquals(renamed.id, prefs.getLastPlayedBookId())
        assertEquals(BookProgress(1, 700), prefs.getBookProgress(dune.id))
        assertEquals(emptyMap<String, String>(), scan(renamed)) // only once
    }

    @Test fun lastBookRenamedDuringTheUpdateIsFound() {
        prefs.saveBookProgress(dune.id, BookProgress(1, 700))
        ResumeSnapshotStore(context).write(dune.toResumeSnapshot("content://tree"))
        assertEquals(mapOf(dune.id to renamed.id), scan(renamed))
        assertEquals(BookProgress(1, 700), prefs.getPlace(renamed.id, renamed.tracks))
    }

    @Test fun nothingIsGuessedForCopiesDifferentFilesOrPresentBooks() {
        scan(dune)
        prefs.savePlace(dune, BookProgress(1, 700))
        assertTrue(scan(dune, renamed).isEmpty()) // the old book is still there: a copy
        assertTrue(scan(book("folder:other", "02.mp3" to 20L, "03.mp3" to 31L)).isEmpty())
        val sizes = mapOf("old" to "20,30", "older" to "20,30")
        assertTrue(PlaceKeeper.match(sizes, mapOf("a" to "20,30", "b" to "20,30")) { 0L }.isEmpty())
        assertTrue(PlaceKeeper.match(mapOf("old" to ""), mapOf("a" to "")) { 0L }.isEmpty())
        assertEquals(mapOf("old" to "a"), PlaceKeeper.match(sizes, mapOf("a" to "20,30")) { if (it == "old") 2L else 1L })
    }

    @Test fun backupRestoresIntoABookThatGainedAFile() {
        prefs.savePlace(dune, BookProgress(1, 700))
        prefs.addBookmark(Bookmark("m", dune.id, 100, "Clue", 1, 1, TrackRef("03.mp3", 30L, 2)))
        val json = ListeningBackupStore(context).export(listOf(dune), 1L).toJson()
        val more = book(dune.id, "01.mp3" to 10L, "02.mp3" to 20L, "03.mp3" to 30L)
        fun restore(text: String) {
            clear()
            ListeningBackupStore(context).restore(ListeningBackup.fromJson(text)!!, listOf(more))
            assertEquals(BookProgress(2, 700), prefs.getPlace(more.id, more.tracks))
            assertEquals("03.mp3", prefs.getBookmarks(more.id).single().file?.name)
        }
        restore(json)
        // A backup made by 1.5.0: numbers and the list of files only.
        restore("""{"format":"audiobook-listening-backup","version":1,"exportedAt":1,"books":[{"id":"${dune.id}",
            "title":"Dune","files":["02.mp3","03.mp3"],"finished":false,"lastPlayedAt":null,
            "progress":{"trackIndex":1,"positionMs":700},
            "bookmarks":[{"id":"m","trackIndex":1,"positionMs":100,"title":"Clue","createdAt":1}]}]}""")
    }
}
