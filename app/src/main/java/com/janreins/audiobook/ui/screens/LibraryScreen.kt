package com.janreins.audiobook.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.janreins.audiobook.data.model.Audiobook
import com.janreins.audiobook.data.BookStatus
import com.janreins.audiobook.data.LibrarySort
import com.janreins.audiobook.data.LibraryFilter
import com.janreins.audiobook.data.LibraryView
import com.janreins.audiobook.data.ShelfLayout
import com.janreins.audiobook.ui.components.Bookshelf
import com.janreins.audiobook.ui.components.SpineState
import com.janreins.audiobook.ui.components.shelfColors
import com.janreins.audiobook.data.LibrarySorting
import com.janreins.audiobook.ui.components.BookCover
import com.janreins.audiobook.ui.components.AudiobookListItem
import com.janreins.audiobook.ui.components.ThemeSelectionDialog
import com.janreins.audiobook.ui.theme.AppThemeMode

/**
 * Clean Minimalism Library screen displaying all audiobooks found in the folder and its sub-folders.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    audiobooks: List<Audiobook>,
    isLoading: Boolean,
    currentPlayingBook: Audiobook?,
    isPlaying: Boolean,
    getSavedPosition: (String) -> Long,
    onBookClick: (Audiobook) -> Unit,
    onMiniPlayerClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onChangeFolderClick: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    currentThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    onSelectThemeMode: (AppThemeMode) -> Unit = {},
    chapterTitle: String? = null,
    libraryVersion: Long = 0L,
    sort: LibrarySort = LibrarySort.TITLE,
    filter: LibraryFilter = LibraryFilter.ALL,
    statusOf: (Audiobook) -> BookStatus = { book ->
        BookStatus(if (book.durationMs > 0) {
            (getSavedPosition(book.id).toFloat() / book.durationMs).coerceIn(0f, 1f)
        } else 0f, false, null)
    },
    onSortChange: (LibrarySort) -> Unit = {},
    onFilterChange: (LibraryFilter) -> Unit = {},
    onMarkFinished: (Audiobook) -> Unit = {},
    onMarkUnplayed: (Audiobook) -> Unit = {},
    message: String? = null,
    onDismissMessage: () -> Unit = {},
    /** Set when [message] is about something that can be taken back. */
    onUndoMessage: (() -> Unit)? = null,
    onBackupClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {},
    scannedFileCount: Int = 0,
    /** Live position in the whole playing book, so its row updates while it plays. */
    playingBookPositionMs: Long? = null,
    view: LibraryView = LibraryView.LIST,
    onViewChange: (LibraryView) -> Unit = {}
) {
    var searchQuery by remember { mutableStateOf("") }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }

    if (showThemeDialog) {
        ThemeSelectionDialog(
            currentThemeMode = currentThemeMode,
            onSelectThemeMode = onSelectThemeMode,
            onDismiss = { showThemeDialog = false }
        )
    }

    val onShelves = view == LibraryView.SHELVES
    // On the bookshelf the shelves already split books by status, so the filter chips are hidden and ignored.
    val activeFilter = if (onShelves) LibraryFilter.ALL else filter
    val filteredAudiobooks = remember(audiobooks, searchQuery, sort, activeFilter, libraryVersion, statusOf) {
        LibrarySorting.apply(audiobooks, statusOf, sort, activeFilter, searchQuery)
    }
    val shelfSections = remember(filteredAudiobooks, statusOf, libraryVersion, onShelves) {
        if (onShelves) ShelfLayout.group(filteredAudiobooks, statusOf) else emptyList()
    }
    val shelfColors = shelfColors()
    val screenBackground = if (onShelves) shelfColors.wall else MaterialTheme.colorScheme.background

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = {
            if (message != null) Snackbar(
                modifier = Modifier.padding(16.dp),
                action = {
                    Row {
                        if (onUndoMessage != null) TextButton(
                            onClick = onUndoMessage,
                            modifier = Modifier.testTag("undo_message_button")
                        ) { Text("Undo") }
                        TextButton(onClick = onDismissMessage) { Text("Dismiss") }
                    }
                }
            ) { Text(message) }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "My Audiobooks",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.3).sp
                            ),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        if (audiobooks.isNotEmpty()) {
                            Text(
                                text = "${audiobooks.size} ${if (audiobooks.size == 1) "audiobook" else "audiobooks"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort library: ${sort.label()}")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            LibrarySort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label()) },
                                    onClick = { showSortMenu = false; onSortChange(option) },
                                    // Show which order is in use now.
                                    trailingIcon = if (option == sort) {
                                        { Icon(Icons.Default.Check, contentDescription = "Selected") }
                                    } else null
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_library_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh library",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = onChangeFolderClick,
                        modifier = Modifier.testTag("change_folder_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = "Change folder",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showMoreMenu = true },
                            modifier = Modifier.testTag("library_more_button")
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            // Theme lives here so the top bar has room for the title on small phones.
                            DropdownMenuItem(
                                text = { Text("App theme") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = when (currentThemeMode) {
                                            AppThemeMode.LIGHT -> Icons.Default.LightMode
                                            AppThemeMode.DARK -> Icons.Default.DarkMode
                                            AppThemeMode.SYSTEM -> Icons.Default.BrightnessAuto
                                        },
                                        contentDescription = null
                                    )
                                },
                                onClick = { showMoreMenu = false; showThemeDialog = true },
                                modifier = Modifier.testTag("theme_button_library")
                            )
                            DropdownMenuItem(
                                text = { Text(if (onShelves) "Show as list" else "Show as bookshelf") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (onShelves) Icons.AutoMirrored.Filled.ViewList else Icons.Default.ViewModule,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    onViewChange(if (onShelves) LibraryView.LIST else LibraryView.SHELVES)
                                },
                                modifier = Modifier.testTag("library_view_toggle")
                            )
                            DropdownMenuItem(
                                text = { Text("Back up progress & bookmarks") },
                                onClick = { showMoreMenu = false; onBackupClick() }
                            )
                            DropdownMenuItem(
                                text = { Text("Restore from backup") },
                                onClick = { showMoreMenu = false; onRestoreClick() }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = screenBackground
                )
            )
        },
        bottomBar = {
            // Persistent Mini-Player Bar if an audiobook is currently active
            if (currentPlayingBook != null) {
                MiniPlayerBar(
                    audiobook = currentPlayingBook,
                    isPlaying = isPlaying,
                    onBarClick = onMiniPlayerClick,
                    chapterTitle = chapterTitle,
                    onTogglePlayPause = onTogglePlayPause
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(screenBackground)
        ) {
            when {
                // First scan of a folder: nothing to show yet. A rescan keeps the list (below).
                isLoading && audiobooks.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                            strokeWidth = 3.dp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = scanningLabel(scannedFileCount),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                audiobooks.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            modifier = Modifier.size(80.dp),
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "No audio files found",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "We didn't find any supported audio files (MP3, M4A, AAC, etc.) in the chosen folder or its sub-folders.",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = onChangeFolderClick,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("pick_different_folder_button")
                        ) {
                            Icon(imageVector = Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Choose a different folder")
                        }
                    }
                }

                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (isLoading) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().testTag("library_refresh_progress")
                            )
                            Text(
                                text = scanningLabel(scannedFileCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                        // Search / Filter Bar (if 2+ books)
                        if (audiobooks.size > 1) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Search audiobooks") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = "Clear search"
                                            )
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                    focusedBorderColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag("search_audiobooks_input")
                            )
                        }

                        if (!onShelves) Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LibraryFilter.entries.forEach { option ->
                                FilterChip(
                                    selected = filter == option,
                                    onClick = { onFilterChange(option) },
                                    label = { Text(option.label()) },
                                    leadingIcon = if (filter == option) {
                                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                                    } else null
                                )
                            }
                        }
                        if (filteredAudiobooks.isEmpty()) {
                            Text(
                                "No audiobooks match your search or filter.",
                                modifier = Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (onShelves) {
                            Bookshelf(
                                sections = shelfSections,
                                stateOf = { book ->
                                    val status = statusOf(book)
                                    val live = playingBookPositionMs
                                        ?.takeIf { book.id == currentPlayingBook?.id && book.durationMs > 0 }
                                        ?.let { (it.toFloat() / book.durationMs).coerceIn(0f, 1f) }
                                    val progress = if (status.finished) 1f else live ?: status.progressFraction
                                    SpineState(progress, status.started || progress > 0f, status.finished)
                                },
                                currentBookId = currentPlayingBook?.id,
                                isPlaying = isPlaying,
                                onBookClick = onBookClick,
                                onMarkFinished = onMarkFinished,
                                onMarkUnplayed = onMarkUnplayed,
                                colors = shelfColors
                            )
                        } else LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = if (currentPlayingBook != null) 20.dp else 24.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(filteredAudiobooks, key = { it.id }) { book ->
                                val isSelected = currentPlayingBook?.id == book.id
                                val savedPos = playingBookPositionMs?.takeIf { isSelected } ?: getSavedPosition(book.id)

                                AudiobookListItem(
                                    audiobook = book,
                                    savedPositionMs = savedPos,
                                    isCurrentlyPlaying = isSelected && isPlaying,
                                    onClick = { onBookClick(book) },
                                    finished = statusOf(book).finished,
                                    onMarkFinished = { onMarkFinished(book) },
                                    onMarkUnplayed = { onMarkUnplayed(book) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Bottom Mini Player bar in Clean Minimalism styling.
 */
@Composable
fun MiniPlayerBar(
    audiobook: Audiobook,
    isPlaying: Boolean,
    onBarClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    chapterTitle: String? = null
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open player", onClick = onBarClick)
            .testTag("mini_player_bar"),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCover(
                book = audiobook,
                modifier = Modifier.size(44.dp),
                cornerRadius = 12.dp
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = audiobook.title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = chapterTitle ?: if (isPlaying) "Playing" else "Paused",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .testTag("mini_player_toggle_button")
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

internal fun scanningLabel(audioFilesFound: Int): String = when (audioFilesFound) {
    0 -> "Scanning folder and sub-folders..."
    1 -> "Scanning folder and sub-folders... 1 audio file found"
    else -> "Scanning folder and sub-folders... $audioFilesFound audio files found"
}

private fun LibrarySort.label(): String = when (this) {
    LibrarySort.TITLE -> "Title"
    LibrarySort.RECENT -> "Recently played"
    LibrarySort.PROGRESS -> "Progress"
    LibrarySort.DURATION -> "Duration"
}

private fun LibraryFilter.label(): String = when (this) {
    LibraryFilter.ALL -> "All"
    LibraryFilter.IN_PROGRESS -> "In progress"
    LibraryFilter.NOT_STARTED -> "Not started"
    LibraryFilter.FINISHED -> "Finished"
}
