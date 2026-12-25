package com.janreins.audiobook

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.janreins.audiobook.data.model.SleepTimerOption
import com.janreins.audiobook.player.ChapterIndex
import com.janreins.audiobook.player.EndOfChapterController
import com.janreins.audiobook.player.EndOfChapterStore
import com.janreins.audiobook.player.EotTarget
import com.janreins.audiobook.player.RawChapter
import com.janreins.audiobook.ui.components.SleepTimerDialog
import com.janreins.audiobook.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndOfChapterControllerTest {
    @get:Rule val composeTestRule = createComposeRule()

    private class Call(val track: Int, val positionMs: Long, val reached: () -> Unit) { var cancelled = false }

    /** File 1 holds chapters A, B and C; file 2 has none of its own. */
    private val chapters = ChapterIndex.build(listOf(
        listOf(RawChapter(0, 40_000, "A"), RawChapter(40_000, 70_000, "B"), RawChapter(70_000, 100_000, "C")) to 100_000L,
        null to 100_000L, null to 100_000L), listOf("File 1", "File 2", "File 3"))
    private var known: ChapterIndex? = chapters
    private val player = SessionPlayerTest.FakePlayer()
    private val store = EndOfChapterStore(ApplicationProvider.getApplicationContext())
    private var pauseAtEnd = false
    private val published = mutableListOf<Boolean>()
    private val calls = mutableListOf<Call>()
    private val active get() = calls.filter { !it.cancelled }.map { it.track to it.positionMs }
    private fun controller() = EndOfChapterController(player, { known }, { pauseAtEnd = it }, { track, position, reached ->
        val call = Call(track, position, reached).also { calls += it }
        val cancel: () -> Unit = { call.cancelled = true }
        cancel
    }, store, { published += it }, { 100_000L }, { 1_100_000L })

    @Test fun pausesWhereTheChapterEndsInsideALongFile() {
        player.change(position = 10_000, ready = true)
        controller().setEnabled(true)
        assertEquals(listOf(0 to 40_000L), active)
        assertFalse(pauseAtEnd)
        assertTrue(published.last())
        calls.last().reached()
        assertFalse(player.playWhenReady)
        assertFalse(published.last())
        assertNull(store.endOfTrackTarget())
        assertEquals(emptyList<Pair<Int, Long>>(), active)
    }

    @Test fun followsAJumpToAnotherChapterAndIgnoresTheOldStop() {
        player.change(position = 10_000, ready = true)
        controller().setEnabled(true)
        val old = calls.last()
        player.seekTo(0, 45_000)
        assertEquals(listOf(0 to 70_000L), active)
        old.reached()
        assertTrue(player.playWhenReady)
        assertTrue(published.last())
    }

    @Test fun lastChapterOfAFileStopsAtTheEndOfTheFile() {
        player.change(position = 80_000, ready = true)
        controller().setEnabled(true)
        assertTrue(pauseAtEnd)
        assertEquals(emptyList<Pair<Int, Long>>(), active)
        player.change(ready = false, reason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertFalse(pauseAtEnd)
        assertFalse(published.last())
    }

    @Test fun chaptersReadLaterMoveTheStopIntoTheFile() {
        known = null
        player.change(position = 10_000, ready = true)
        val controller = controller()
        controller.setEnabled(true)
        assertTrue(pauseAtEnd)
        known = chapters
        controller.chaptersChanged()
        assertFalse(pauseAtEnd)
        assertEquals(listOf(0 to 40_000L), active)
    }

    @Test fun switchingOffOrOpeningAnotherBookRemovesTheStop() {
        val controller = controller()
        controller.setEnabled(true)
        controller.setEnabled(false)
        assertEquals(emptyList<Pair<Int, Long>>(), active)
        assertFalse(pauseAtEnd)
        controller.setEnabled(true)
        player.load(bookId = "other")
        assertEquals(emptyList<Pair<Int, Long>>(), active)
        assertFalse(pauseAtEnd)
        assertFalse(published.last())
    }

    @Test fun survivesAServiceRestart() {
        player.change(position = 45_000)
        val first = controller()
        first.setEnabled(true)
        first.release()
        assertEquals(EotTarget("book", 0, 100_000L, 1_100_000L), store.endOfTrackTarget())
        assertEquals(emptyList<Pair<Int, Long>>(), active)
        controller()
        assertEquals(listOf(0 to 70_000L), active)
        assertTrue(published.last())
    }

    @Test fun dialogOffersItOnlyForBooksWithChaptersInsideAFile() {
        val offer = androidx.compose.runtime.mutableStateOf(false)
        val chosen = mutableListOf<SleepTimerOption>()
        composeTestRule.setContent {
            AudiobookTheme {
                SleepTimerDialog(currentOption = SleepTimerOption.OFF, remainingSeconds = null, onDismiss = {},
                    onSelectOption = { chosen += it }, offerEndOfChapter = offer.value)
            }
        }
        composeTestRule.onNodeWithTag("sleep_timer_option_END_OF_CHAPTER").assertDoesNotExist()
        offer.value = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sleep_timer_option_END_OF_CHAPTER").performScrollTo().performClick()
        assertEquals(listOf(SleepTimerOption.END_OF_CHAPTER), chosen)
    }
}
