package com.janreins.audiobook.player

import androidx.core.net.toUri
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.janreins.audiobook.data.ChapterRepository
import com.janreins.audiobook.data.LibraryStateStore
import com.janreins.audiobook.data.FolderAccess
import com.janreins.audiobook.data.ResumeSnapshotStore
import com.janreins.audiobook.data.toBook
import com.janreins.audiobook.data.toResumeSnapshot
import com.janreins.audiobook.data.PreferencesManager
import com.janreins.audiobook.data.BookPlaces
import com.janreins.audiobook.data.model.BookProgress
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.model.SleepTimerOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@OptIn(UnstableApi::class)
object AudiobookPlayerManager {
    private const val PLAYBACK_ERROR = "Unable to play audio file. It might be corrupted or moved."
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var appContext: Context? = null
    private var prefsManager: PreferencesManager? = null
    private var libraryStateStore: LibraryStateStore? = null
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val pendingActions = mutableListOf<(MediaController) -> Unit>()
    private val saveThrottle = PlaybackPositions.SaveThrottle()
    private var positionTrackerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var lastSleepVolume = 1f
    private var sleepCountdown: SleepCountdown? = null
    private var applyingFinished = false
    private val knownBooks = mutableMapOf<String, Audiobook>()
    private val jumpUndo = JumpUndo(SystemClock::elapsedRealtime)
    val placeBeforeJump: StateFlow<PlaceBeforeJump?> = jumpUndo.offer

    private val _currentBook = MutableStateFlow<Audiobook?>(null)
    val currentBook: StateFlow<Audiobook?> = _currentBook.asStateFlow()
    private val _currentTrackIndex = MutableStateFlow(0)
    val currentTrackIndex = _currentTrackIndex.asStateFlow()
    private val _trackCount = MutableStateFlow(1)
    val trackCount = _trackCount.asStateFlow()

    private val _chapters = MutableStateFlow<ChapterIndex?>(null)
    val chapters: StateFlow<ChapterIndex?> = _chapters.asStateFlow()
    private val _currentChapter = MutableStateFlow(0)
    val currentChapter: StateFlow<Int> = _currentChapter.asStateFlow()

    init {
        scope.launch {
            ChapterRepository.indexes.collect {
                _chapters.value = _currentBook.value?.id?.let(it::get)
                _currentChapter.value = _chapters.value?.indexAt(_currentTrackIndex.value, _currentPositionMs.value) ?: 0
            }
        }
    }

    private fun bookId(item: MediaItem?) = item?.mediaId?.substringBeforeLast("#")

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()
    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()
    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()
    private val _activeSleepOption = MutableStateFlow(SleepTimerOption.OFF)
    val activeSleepOption: StateFlow<SleepTimerOption> = _activeSleepOption.asStateFlow()
    private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)
    val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            if (isPlaying && !applyingFinished) _currentBook.value?.let { book ->
                // Any playback start (app, notification, headset) counts as "recently played".
                libraryStateStore?.setLastPlayedAt(book.id, System.currentTimeMillis())
                // Listening again (e.g. from the notification after the end) means it is no longer finished.
                if (libraryStateStore?.isFinished(book.id) == true) libraryStateStore?.setFinished(book.id, false)
            }
            // The sleep countdown only runs while audio plays, so a pause doesn't use up the timer.
            sleepCountdown?.let { if (isPlaying) it.resume(SystemClock.elapsedRealtime()) else it.pause(SystemClock.elapsedRealtime()) }
            if (isPlaying) startPositionTracker() else {
                positionTrackerJob?.cancel()
                saveCurrentPosition()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                _activeSleepOption.value.stopsAtPlace) {
                setSleepTimer(SleepTimerOption.OFF)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = controller ?: return
            updatePosition(player)
            // An empty queue (after mark finished) also reports ENDED; it must not re-mark the book Finished.
            if (playbackState == Player.STATE_ENDED && !applyingFinished && player.currentMediaItem != null) {
                _isPlaying.value = false
                _currentBook.value?.let { libraryStateStore?.setFinished(it.id, true) }
                persistPosition()
                player.pause()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = controller ?: return
            if (mediaItem != null && _currentBook.value?.id != bookId(mediaItem)) {
                persistPosition()
                _currentBook.value = knownBooks[bookId(mediaItem)]
            }
            updatePosition(player)
            persistPosition()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
        ) {
            val player = controller ?: return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                recordJump(oldPosition, newPosition)
                clearFinishedIfSeekedAway(player, newPosition)
            }
            if (oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId) {
                updatePosition(player)
                persistPosition()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _errorMessage.value = PLAYBACK_ERROR
            saveCurrentPosition()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            val speed = SpeedSteps.snap(playbackParameters.speed)
            _playbackSpeed.value = speed
            prefsManager?.savePlaybackSpeed(speed)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            updatePosition(player)
        }
    }

    /** Covers every seek, also from the notification, lock screen and headset. */
    private fun recordJump(from: Player.PositionInfo, to: Player.PositionInfo) {
        val book = _currentBook.value ?: return
        if (applyingFinished || bookId(from.mediaItem) != book.id || bookId(to.mediaItem) != book.id) return
        // Play on a finished book starts it again; that is not a stray tap.
        val restarted = to.mediaItemIndex == 0 && to.positionMs == 0L && libraryStateStore?.isFinished(book.id) == true
        if (!restarted) jumpUndo.onSeek(placeIn(book, from.mediaItemIndex, from.positionMs), to.mediaItemIndex, to.positionMs)
    }

    private fun placeIn(book: Audiobook, index: Int, positionMs: Long) =
        PlaceBeforeJump(book.id, index, book.tracks.getOrNull(index)?.documentId, positionMs)

    /** Returns to the place before the last jump. Playing or paused stays as it is. */
    fun undoJump() {
        val place = jumpUndo.offer.value ?: return
        jumpUndo.clear()
        val book = _currentBook.value?.takeIf { it.id == place.bookId } ?: return
        val index = if (place.documentId == null) place.trackIndex
            else book.tracks.indexOfFirst { it.documentId == place.documentId }
        if (index < 0) return
        withController { player ->
            if (bookId(player.currentMediaItem) != book.id || index >= player.mediaItemCount) return@withController
            jumpUndo.ignoreSeekTo(index, place.positionMs)
            player.seekTo(index, place.positionMs)
            updatePosition(player)
            persistPosition()
        }
    }

    fun dismissUndoJump() = jumpUndo.clear()

    private fun clearFinishedIfSeekedAway(player: Player, position: Player.PositionInfo) {
        if (applyingFinished) return
        val book = _currentBook.value ?: return
        val store = libraryStateStore ?: return
        if (bookId(position.mediaItem) != book.id || !store.isFinished(book.id)) return
        val atEnd = CompletionRules.isAtEnd(
            position.mediaItemIndex, player.mediaItemCount, position.positionMs,
            trackDuration(book, position.mediaItemIndex, player), finished = true
        )
        if (!CompletionRules.finishedAfterSeek(wasFinished = true, atEnd = atEnd)) store.setFinished(book.id, false)
    }

    /** The library's duration for [index], or the player's once it is known for the current item. */
    private fun trackDuration(book: Audiobook, index: Int, player: Player?): Long {
        val known = book.tracks.getOrNull(index)?.durationMs ?: if (index == 0) book.durationMs else 0L
        if (known > 0L) return known
        return if (player != null && player.currentMediaItemIndex == index && player.duration != C.TIME_UNSET) {
            player.duration
        } else 0L
    }

    fun initialize(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            prefsManager = PreferencesManager(requireNotNull(appContext))
            libraryStateStore = LibraryStateStore(requireNotNull(appContext))
            _playbackSpeed.value = SpeedSteps.snap(prefsManager?.getPlaybackSpeed() ?: 1f)
            restoreLastBook()
        }
        connect()
    }

    /** Once per process from initialize; UI only, with no playlist or player commands. */
    fun restoreLastBook() {
        if (_currentBook.value != null) return
        val application = appContext ?: return
        val snapshot = ResumeSnapshotStore(application).read() ?: return
        if (!FolderAccess.hasPersistedReadAccess(application.contentResolver, snapshot.folderUri.toUri())) return
        val book = snapshot.toBook()
        knownBooks[book.id] = book
        _currentBook.value = book
        val saved = prefsManager?.getPlace(book.id, book.tracks) ?: BookProgress()
        _currentTrackIndex.value = saved.trackIndex.coerceIn(0, book.trackCount - 1)
        _currentPositionMs.value = saved.positionMs.coerceAtLeast(0L)
        _trackCount.value = book.trackCount
        _durationMs.value = trackDuration(book, _currentTrackIndex.value, null)
        ChapterRepository.ensureLoaded(book)
        _chapters.value = ChapterRepository.indexes.value[book.id]
        _currentChapter.value = _chapters.value?.indexAt(_currentTrackIndex.value, _currentPositionMs.value) ?: 0
    }

    /**
     * A successful scan refreshes the snapshot; an unreadable root keeps it for a later retry.
     * [moved] maps the old id of a renamed or moved book to its new one.
     */
    fun reconcileLibrary(books: List<Audiobook>, scanSucceeded: Boolean, moved: Map<String, String> = emptyMap()) {
        if (!scanSucceeded) return
        val application = appContext ?: return
        val store = ResumeSnapshotStore(application)
        val snapshot = store.read() ?: return
        val fresh = books.find { it.id == snapshot.bookId } ?: books.find { it.id == moved[snapshot.bookId] }
        if (fresh != null) {
            val refreshed = fresh.toResumeSnapshot(snapshot.folderUri)
            if (refreshed != snapshot) saveSnapshot(fresh, snapshot.folderUri)
            knownBooks[fresh.id] = fresh
            val loaded = _currentBook.value?.takeIf { it.id == snapshot.bookId }
            if (loaded != null && (loaded.id != fresh.id || fileIds(loaded) != fileIds(fresh))) {
                switchFiles(loaded, fresh)
            } else if (loaded != null) {
                _currentBook.value = fresh
                _currentTrackIndex.value = _currentTrackIndex.value.coerceIn(0, fresh.trackCount - 1)
                _trackCount.value = fresh.trackCount
                _durationMs.value = trackDuration(fresh, _currentTrackIndex.value, controller)
                ChapterRepository.ensureLoaded(fresh)
            }
        } else {
            store.clear()
            if (_currentBook.value?.id == snapshot.bookId && controller?.currentMediaItem == null) {
                _currentBook.value = null
                _chapters.value = null
                _currentChapter.value = 0
                _currentTrackIndex.value = 0
                _currentPositionMs.value = 0L
                _durationMs.value = 0L
                _trackCount.value = 1
                knownBooks.remove(snapshot.bookId)
            }
        }
    }

    private fun fileIds(book: Audiobook) = BookMediaItems.tracks(book).map { it.documentId }

    /**
     * The loaded book's files were added, removed, renamed or moved. The queue still has the old files, so
     * its numbers would be saved for the wrong ones: give the player the new files at the same place.
     */
    private fun switchFiles(old: Audiobook, fresh: Audiobook) {
        fun moved(index: Int, positionMs: Long) = BookPlaces.progress(
            BookProgress(index, positionMs), BookPlaces.refAt(old.tracks, index), fresh.tracks)
        val place = moved(_currentTrackIndex.value, _currentPositionMs.value)
        _currentBook.value = fresh
        _currentTrackIndex.value = place.trackIndex.coerceIn(0, fresh.trackCount - 1)
        _currentPositionMs.value = place.positionMs
        _trackCount.value = fresh.trackCount
        _durationMs.value = trackDuration(fresh, _currentTrackIndex.value, null)
        ChapterRepository.ensureLoaded(fresh)
        _chapters.value = ChapterRepository.indexes.value[fresh.id]
        _currentChapter.value = _chapters.value?.indexAt(_currentTrackIndex.value, _currentPositionMs.value) ?: 0
        persistPosition()
        withController { player ->
            if (_currentBook.value?.id != fresh.id || player.currentMediaItem == null ||
                bookId(player.currentMediaItem) != old.id) return@withController
            val live = moved(player.currentMediaItemIndex, player.currentPosition)
            player.setMediaItems(BookMediaItems.forBook(fresh), live.trackIndex, live.positionMs)
            updatePosition(player)
            persistPosition()
        }
    }

    private fun saveSnapshot(book: Audiobook, folderUri: String?) {
        val application = appContext ?: return
        if (folderUri.isNullOrBlank()) return
        try { ResumeSnapshotStore(application).write(book.toResumeSnapshot(folderUri)) }
        catch (e: java.io.IOException) { Log.w("AudiobookPlayerManager", "Could not save resume snapshot", e) }
    }

    private fun connect() {
        val application = appContext ?: return
        if (controller != null || controllerFuture != null) return
        val token = SessionToken(application, ComponentName(application, PlaybackService::class.java))
        val future = MediaController.Builder(application, token)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (AudiobookPlayerManager.controller === controller) syncEndOfTrack(extras)
                }

                override fun onDisconnected(disconnected: MediaController) {
                    if (controller !== disconnected) return
                    persistPosition()
                    positionTrackerJob?.cancel()
                    // The service (and its end-of-track flag and volume) is gone; a stale countdown
                    // would otherwise pause a later session unexpectedly.
                    cancelSleepTimerLocally()
                    _isPlaying.value = false
                    controller = null
                    controllerFuture = null
                }
            }).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture === future) {
                try {
                    val connected = future.get()
                    controller = connected
                    connected.addListener(listener)
                    syncEndOfTrack(connected.sessionExtras)
                    // Preserve the stored speed before initial controller state is mirrored.
                    connected.setPlaybackSpeed(_playbackSpeed.value)
                    val actions = pendingActions.toList()
                    pendingActions.clear()
                    actions.forEach { runAction(connected, it) }
                    if (controller === connected) {
                        // A cold resume may have loaded/started before this controller connected.
                        knownBooks[bookId(connected.currentMediaItem)]?.let { _currentBook.value = it }
                        updatePosition(connected)
                        if (connected.currentMediaItem != null) listener.onIsPlayingChanged(connected.isPlaying)
                    }
                } catch (_: Exception) {
                    controllerFuture = null
                    _errorMessage.value = PLAYBACK_ERROR
                }
            }
        }, ContextCompat.getMainExecutor(application))
    }

    private fun withController(action: (MediaController) -> Unit) {
        val connected = controller
        if (connected != null) runAction(connected, action) else {
            pendingActions.add(action)
            connect()
        }
    }

    private fun runAction(player: MediaController, action: (MediaController) -> Unit) {
        try {
            action(player)
        } catch (_: Exception) {
            _errorMessage.value = PLAYBACK_ERROR
        }
    }

    fun playBook(context: Context, book: Audiobook, customStartPosMs: Long? = null,
                 customTrackIndex: Int? = null) {
        initialize(context)
        ChapterRepository.ensureLoaded(book)
        knownBooks[book.id] = book
        _errorMessage.value = null
        withController { player ->
            val tracks = BookMediaItems.tracks(book)
            val sameBook = bookId(player.currentMediaItem) == book.id
            val saved = prefsManager?.getPlace(book.id, book.tracks) ?: BookProgress()
            val finishedFlag = libraryStateStore?.isFinished(book.id) == true
            val explicit = customStartPosMs != null || customTrackIndex != null
            val cold = if (!sameBook) CompletionRules.coldStart(tracks.size,
                { trackDuration(book, it, null) }, saved, finishedFlag) else null
            val restartFinished = !explicit && (cold?.restart ?: CompletionRules.restartOnPlay(
                player.playbackState == Player.STATE_ENDED, finishedFlag,
                CompletionRules.isAtEnd(player.currentMediaItemIndex, tracks.size, player.currentPosition,
                    trackDuration(book, player.currentMediaItemIndex, player), finishedFlag)))
            val requestedIndex = (customTrackIndex ?: if (restartFinished) 0
                else if (sameBook) player.currentMediaItemIndex else if (explicit) saved.trackIndex else requireNotNull(cold).index).coerceIn(tracks.indices)
            val position = customStartPosMs ?: if (restartFinished || customTrackIndex != null) 0L
                else if (sameBook) player.currentPosition
                else if (explicit) saved.positionMs else requireNotNull(cold).positionMs
            val index = requestedIndex
            val start = PlaybackPositions.clamp(position, trackDuration(book, index, if (sameBook) player else null))
            // Explicit positions mean listening again, even within the end tolerance. Clear Finished
            // before session play so its restart rule cannot override a bookmark or chapter seek.
            if (restartFinished || customStartPosMs != null || customTrackIndex != null) {
                libraryStateStore?.setFinished(book.id, false)
            }
            if (restartFinished) {
                prefsManager?.saveBookProgress(book.id, BookProgress())
            }
            if (sameBook) {
                _currentBook.value = book
                _chapters.value = ChapterRepository.indexes.value[book.id]
                _currentChapter.value = _chapters.value?.indexAt(player.currentMediaItemIndex, player.currentPosition) ?: 0
                if (restartFinished || customStartPosMs != null || customTrackIndex != null) {
                    if (restartFinished) jumpUndo.ignoreSeekTo(index, start)
                    player.seekTo(index, start)
                    updatePosition(player)
                    persistPosition()
                }
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            } else {
                saveCurrentPosition()
                // A bookmark or chapter tapped before the book was loaded, for example after an app restart.
                if (_currentBook.value?.id != book.id) jumpUndo.clear()
                else if (explicit) jumpUndo.onSeek(placeIn(book, _currentTrackIndex.value, _currentPositionMs.value), index, start)
                _currentBook.value = book
                _chapters.value = ChapterRepository.indexes.value[book.id]
                _currentChapter.value = _chapters.value?.indexAt(index, start) ?: 0
                // Book change: let the library re-sort (it does not re-sort on routine progress saves).
                libraryStateStore?.notifyProgressChanged()
                _currentTrackIndex.value = index
                _trackCount.value = tracks.size
                _durationMs.value = tracks[index].durationMs
                _currentPositionMs.value = start
                prefsManager?.saveLastPlayedBookId(book.id)
                saveSnapshot(book, prefsManager?.getFolderUri())
                val items = BookMediaItems.forBook(book)
                player.setMediaItems(items, index, start)
                // The previous book may have kept an old folder's access after a folder change; it is free now.
                appContext?.let { FolderAccess.releaseUnusedTrees(it.contentResolver,
                    prefsManager?.getFolderUri()?.toUri(), book) }
                player.prepare()
                player.setPlaybackSpeed(_playbackSpeed.value)
                player.play()
                persistPosition()
            }
        }
    }

    fun previous() = navigateChapter(forward = false)
    fun next() = navigateChapter(forward = true)

    /** Same rules as the notification/headset (SessionPlayer), as a direct seek so the saved position is exact. */
    private fun navigateChapter(forward: Boolean) = withController { player ->
        val index = _currentBook.value?.id?.takeIf { it == bookId(player.currentMediaItem) }
            ?.let { ChapterRepository.indexes.value[it] }
        if (!ChapterNavigation.seek(player, index, forward)) return@withController
        updatePosition(player)
        persistPosition()
    }
    /** Plays from the chapter's exact start. */
    fun jumpToChapter(chapter: BookChapter) {
        val book = _currentBook.value ?: return
        withController { player ->
            if (bookId(player.currentMediaItem) == book.id && chapter.trackIndex < player.mediaItemCount) {
                libraryStateStore?.setFinished(book.id, false)
                player.seekTo(chapter.trackIndex, chapter.startMs)
                updatePosition(player)
                persistPosition()
                player.play()
            } else appContext?.let { playBook(it, book, chapter.startMs, chapter.trackIndex) }
        }
    }

    fun togglePlayPause(context: Context? = null) {
        if (context != null) initialize(context)
        withController { player ->
            if (player.playWhenReady) pause() else resume()
        }
    }

    fun resume(context: Context? = null) {
        if (context != null) initialize(context)
        withController { player ->
            val current = _currentBook.value
            if (PlayDecision.needsPlayBook(player.currentMediaItem != null,
                    current != null && bookId(player.currentMediaItem) == current.id, player.playbackState,
                    current != null && libraryStateStore?.isFinished(current.id) == true,
                    player.currentMediaItemIndex, player.mediaItemCount, player.currentPosition,
                    current?.let { trackDuration(it, player.currentMediaItemIndex, player) } ?: 0L)) {
                // Reload an empty queue or restart a completed book before SessionPlayer's smart rewind.
                val application = appContext
                if (current != null && application != null) playBook(application, current)
            } else {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        }
    }

    fun pause(context: Context? = null) {
        if (context != null) initialize(context)
        withController { player -> player.pause(); saveCurrentPosition() }
    }

    fun seekTo(positionMs: Long) = withController { seek(it, positionMs) }

    private fun seek(player: MediaController, positionMs: Long) {
        // Queue cleared by mark finished: there is nothing to seek in, and the empty player's position (0)
        // must not overwrite the stored end of the book. Play restarts it instead.
        if (player.currentMediaItem == null) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: _durationMs.value
        val position = SeekMath.clampSeek(positionMs, 0, duration)
        player.seekTo(position)
        _currentPositionMs.value = position
        persistPosition()
    }

    fun skip(deltaMs: Long) = withController { player ->
        seek(player, SeekMath.clampSeek(player.currentPosition, deltaMs, player.duration))
    }

    fun setPlaybackSpeed(speed: Float) {
        if (!speed.isFinite() || speed <= 0f) return
        val snapped = SpeedSteps.snap(speed)
        _playbackSpeed.value = snapped
        prefsManager?.savePlaybackSpeed(snapped)
        withController { it.setPlaybackSpeed(snapped) }
    }

    private fun syncEndOfTrack(extras: Bundle) {
        if (_activeSleepOption.value.minutes > 0) return
        _activeSleepOption.value = when {
            extras.getBoolean(EndOfChapterController.EXTRA_END_OF_CHAPTER) -> SleepTimerOption.END_OF_CHAPTER
            extras.getBoolean(EndOfTrackController.EXTRA_END_OF_TRACK) -> SleepTimerOption.END_OF_TRACK
            else -> SleepTimerOption.OFF
        }
    }

    private fun cancelSleepTimerLocally() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepCountdown = null
        lastSleepVolume = 1f
        _activeSleepOption.value = SleepTimerOption.OFF
        _sleepTimerRemainingSeconds.value = null
    }

    fun setSleepTimer(option: SleepTimerOption, context: Context? = null) {
        if (context != null) initialize(context)
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepCountdown = null
        _activeSleepOption.value = option
        _sleepTimerRemainingSeconds.value = null
        lastSleepVolume = 1f
        withController { player ->
            player.volume = 1f
            player.sendCustomCommand(PlaybackService.END_OF_TRACK, Bundle().apply {
                putBoolean("enabled", option == SleepTimerOption.END_OF_TRACK)
                putBoolean("chapter", option == SleepTimerOption.END_OF_CHAPTER)
            })
        }
        if (option.minutes <= 0) return
        // Set while paused, the timer waits and starts counting once playback starts.
        val countdown = SleepCountdown(option.minutes * 60_000L, SystemClock.elapsedRealtime(), _isPlaying.value)
        sleepCountdown = countdown
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remainingMs = countdown.remainingMs(SystemClock.elapsedRealtime())
                _sleepTimerRemainingSeconds.value = SleepCountdown.displaySeconds(remainingMs)
                if (remainingMs == 0L) {
                    sleepCountdown = null
                    pause()
                    lastSleepVolume = 1f
                    withController { it.volume = 1f }
                    _activeSleepOption.value = SleepTimerOption.OFF
                    _sleepTimerRemainingSeconds.value = null
                    break
                }
                val volume = if (prefsManager?.getSleepFadeOut() != false) SleepFade.volumeFor(remainingMs) else 1f
                if (volume != lastSleepVolume) {
                    lastSleepVolume = volume
                    withController { it.volume = volume }
                }
                delay(250)
            }
        }
    }

    fun extendSleepTimer() {
        val countdown = sleepCountdown ?: return
        countdown.extend(300_000L)
        _sleepTimerRemainingSeconds.value = SleepCountdown.displaySeconds(countdown.remainingMs(SystemClock.elapsedRealtime()))
        lastSleepVolume = 1f
        withController { it.volume = 1f }
    }

    private fun updatePosition(player: Player) {
        if (applyingFinished) return
        _chapters.value = _currentBook.value?.id?.let { ChapterRepository.indexes.value[it] }
        if (bookId(player.currentMediaItem) != _currentBook.value?.id || player.currentMediaItem == null) return
        _currentTrackIndex.value = if (player.playbackState == Player.STATE_ENDED) {
            (_currentBook.value?.trackCount ?: player.mediaItemCount).coerceAtLeast(1) - 1
        } else player.currentMediaItemIndex.coerceAtLeast(0)
        _trackCount.value = player.mediaItemCount.coerceAtLeast(1)
        _durationMs.value = _currentBook.value?.tracks?.getOrNull(_currentTrackIndex.value)?.durationMs
            ?: _currentBook.value?.durationMs ?: 0L
        if (player.duration != C.TIME_UNSET) _durationMs.value = player.duration.coerceAtLeast(0L)
        _currentPositionMs.value = if (player.playbackState == Player.STATE_ENDED) {
            PlaybackPositions.positionAfterCompletion(_durationMs.value)
        } else player.currentPosition.coerceAtLeast(0L)
        _currentChapter.value = _chapters.value?.indexAt(_currentTrackIndex.value, _currentPositionMs.value) ?: 0
    }

    /** Prefer the live duration when marking the current last track Finished. */
    fun finishedProgress(book: Audiobook): BookProgress {
        val last = book.trackCount - 1
        val player = controller
        val duration = if (player != null && bookId(player.currentMediaItem) == book.id &&
            player.currentMediaItemIndex == last && player.duration > 0L && player.duration != C.TIME_UNSET) {
            player.duration
        } else book.tracks.getOrNull(last)?.durationMs ?: book.durationMs
        return BookProgress(last, duration.coerceAtLeast(0L))
    }

    /** Unload without seeking: a deferred seek must never clear the stored Finished flag. */
    fun applyFinished(bookId: String, progress: BookProgress) {
        val book = _currentBook.value?.takeIf { it.id == bookId } ?: return
        withController { player ->
            if (_currentBook.value?.id != bookId ||
                (player.currentMediaItem != null && bookId(player.currentMediaItem) != bookId)) return@withController
            applyingFinished = true
            try {
                player.pause()
                jumpUndo.clear()
                positionTrackerJob?.cancel()
                _isPlaying.value = false
                _currentTrackIndex.value = progress.trackIndex
                _currentPositionMs.value = progress.positionMs
                _durationMs.value = progress.positionMs
                _currentChapter.value = _chapters.value?.indexAt(progress.trackIndex, progress.positionMs) ?: 0
                prefsManager?.savePlace(book, progress)
                player.stop()
                player.clearMediaItems()
            } finally {
                applyingFinished = false
            }
            libraryStateStore?.notifyProgressChanged()
        }
    }

    /**
     * Applies a library "mark unplayed" to the selected book so the player cannot overwrite it on
     * its next save. Other books only need the stored progress, which the caller has already written.
     */
    fun applyStoredProgress(bookId: String, progress: BookProgress) {
        val book = _currentBook.value ?: return
        if (book.id != bookId) return
        withController { player ->
            if (player.currentMediaItem != null && bookId(player.currentMediaItem) != bookId) return@withController
            player.pause()
            val index = progress.trackIndex.coerceIn(0, book.trackCount - 1)
            jumpUndo.clear()
            jumpUndo.ignoreSeekTo(index, progress.positionMs.coerceAtLeast(0L))
            _durationMs.value = trackDuration(book, index, player)
            _currentChapter.value = _chapters.value?.indexAt(index, progress.positionMs) ?: 0
            if (player.currentMediaItem != null) player.seekTo(index, progress.positionMs.coerceAtLeast(0L))
            _currentTrackIndex.value = index
            _currentPositionMs.value = progress.positionMs.coerceAtLeast(0L)
            prefsManager?.savePlace(book, progress)
            libraryStateStore?.notifyProgressChanged()
        }
    }

    fun saveCurrentPosition() {
        controller?.let { updatePosition(it) }
        persistPosition()
    }

    private fun persistPosition() {
        val book = _currentBook.value ?: return
        prefsManager?.savePlace(book, BookProgress(_currentTrackIndex.value, _currentPositionMs.value))
        saveThrottle.markSaved(SystemClock.elapsedRealtime())
    }

    private fun startPositionTracker() {
        positionTrackerJob?.cancel()
        positionTrackerJob = scope.launch {
            while (isActive && controller?.isPlaying == true) {
                controller?.let { updatePosition(it) }
                jumpUndo.expire()
                if (saveThrottle.shouldSave(SystemClock.elapsedRealtime())) persistPosition()
                delay(500)
            }
        }
    }

    fun stop() = withController { player ->
        player.pause()
        saveCurrentPosition()
        player.stop()
        player.clearMediaItems()
        setSleepTimer(SleepTimerOption.OFF)
        _isPlaying.value = false
        positionTrackerJob?.cancel()
    }

    fun release() {
        stop()
        withController { player ->
            player.removeListener(listener)
            player.release()
            controller = null
            controllerFuture = null
        }
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepCountdown = null
        _activeSleepOption.value = SleepTimerOption.OFF
        _sleepTimerRemainingSeconds.value = null
    }

    fun clearErrorMessage() { _errorMessage.value = null }
}
