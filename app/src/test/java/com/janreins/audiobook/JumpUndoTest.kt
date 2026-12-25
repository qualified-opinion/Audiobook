package com.janreins.audiobook

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.model.SleepTimerOption
import com.janreins.audiobook.player.JumpUndo
import com.janreins.audiobook.player.PlaceBeforeJump
import com.janreins.audiobook.ui.screens.LibraryScreen
import com.janreins.audiobook.ui.screens.PlayerScreen
import com.janreins.audiobook.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JumpUndoTest {
    @get:Rule val composeTestRule = createComposeRule()

    private var now = 1_000_000L
    private val undo = JumpUndo { now }
    private val offer get() = undo.offer.value
    private fun place(track: Int, ms: Long, book: String = "book") = PlaceBeforeJump(book, track, "doc$track", ms)

    @Test fun aLongJumpOrAnotherFileOffersTheOldPlace() {
        undo.onSeek(place(0, 600_000), 0, 1_200_000)
        assertEquals(place(0, 600_000), offer)
        undo.clear()
        undo.onSeek(place(1, 10_000), 2, 10_000)
        assertEquals(place(1, 10_000), offer)
    }

    @Test fun ordinarySkipsAndTheVeryStartOfABookOfferNothing() {
        undo.onSeek(place(0, 600_000), 0, 660_000)
        assertNull(offer)
        undo.onSeek(place(0, 600_000), 0, 540_000)
        assertNull(offer)
        undo.onSeek(place(0, 1_000), 3, 0)
        assertNull(offer)
    }

    @Test fun severalJumpsInARowGoBackToBeforeTheFirst() {
        undo.onSeek(place(0, 600_000), 0, 1_200_000)
        now += 10_000
        undo.onSeek(place(0, 1_210_000), 1, 0)
        assertEquals(place(0, 600_000), offer)
        now += JumpUndo.SAME_SEARCH_MS + 1
        undo.onSeek(place(1, 40_000), 2, 0)
        assertEquals(place(1, 40_000), offer)
    }

    @Test fun returningByHandTakesTheOfferAway() {
        undo.onSeek(place(0, 600_000), 0, 1_200_000)
        now += 5_000
        undo.onSeek(place(0, 1_205_000), 0, 605_000)
        assertNull(offer)
    }

    @Test fun anotherBookNeverInheritsThePlace() {
        undo.onSeek(place(0, 600_000), 0, 1_200_000)
        undo.onSeek(place(2, 70_000, "other"), 0, 0)
        assertEquals(place(2, 70_000, "other"), offer)
    }

    @Test fun theAppsOwnSeeksAreNotStrayTaps() {
        undo.ignoreSeekTo(0, 600_000)
        undo.onSeek(place(3, 50_000), 0, 600_000)
        undo.onSeek(place(3, 50_000), 0, 600_000)
        assertNull(offer)
        undo.onSeek(place(0, 600_000), 2, 0)
        assertEquals(place(0, 600_000), offer)
    }

    @Test fun theOfferRunsOut() {
        undo.onSeek(place(0, 600_000), 0, 1_200_000)
        now += JumpUndo.MAX_AGE_MS
        undo.expire()
        assertEquals(place(0, 600_000), offer)
        now += 1
        undo.expire()
        assertNull(offer)
    }

    private val book = Audiobook("folder:a", Uri.parse("content://books/a"), "Dune", "Dune.m4b", durationMs = 7_200_000)

    @Test fun playerOffersTheWayBack() {
        var undone = 0
        composeTestRule.setContent {
            AudiobookTheme {
                PlayerScreen(audiobook = book, isPlaying = false, currentPositionMs = 0, durationMs = 7_200_000,
                    playbackSpeed = 1f, activeSleepOption = SleepTimerOption.OFF, sleepTimerRemainingSeconds = null,
                    bookmarks = emptyList(), errorMessage = null, onBackClick = {}, onTogglePlayPause = {}, onSeek = {},
                    onSkipBackward15s = {}, onSkipBackward1m = {}, onSkipForward15s = {}, onSkipForward1m = {},
                    onSetPlaybackSpeed = {}, onSetSleepTimer = {}, onAddBookmark = { _, _, _ -> },
                    onSelectBookmark = {}, onDeleteBookmark = {}, onDismissError = {},
                    placeBeforeJump = PlaceBeforeJump(book.id, 0, null, 3_723_000), onUndoJump = { undone++ })
            }
        }
        composeTestRule.onNodeWithTag("undo_jump_button").performScrollTo().performClick()
        assertEquals(1, undone)
    }

    @Test fun libraryMessageOffersUndoOnlyWhenThereIsSomethingToUndo() {
        var undone = 0
        val undoAction = androidx.compose.runtime.mutableStateOf<(() -> Unit)?>({ undone++ })
        composeTestRule.setContent {
            AudiobookTheme {
                LibraryScreen(audiobooks = listOf(book), isLoading = false, currentPlayingBook = null, isPlaying = false,
                    getSavedPosition = { 0L }, onBookClick = {}, onMiniPlayerClick = {}, onTogglePlayPause = {},
                    onChangeFolderClick = {}, onRefresh = {}, message = "Marked", onUndoMessage = undoAction.value)
            }
        }
        composeTestRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        assertEquals(1, undone)
        undoAction.value = null
        composeTestRule.onNodeWithText("Undo").assertDoesNotExist()
        composeTestRule.onNodeWithText("Dismiss").assertIsDisplayed()
    }
}
