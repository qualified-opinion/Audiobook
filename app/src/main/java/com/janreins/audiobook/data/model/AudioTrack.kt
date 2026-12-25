package com.janreins.audiobook.data.model

import android.net.Uri

data class AudioTrack(
    val uri: Uri,
    val documentId: String,
    val fileName: String,
    val title: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val lastModified: Long = 0L
)

/**
 * The file a place was saved in. [fileCount] is how many files the book had then; [sizeBytes] is 0 when
 * unknown (backups made by older versions only have names).
 */
data class TrackRef(val name: String, val sizeBytes: Long = 0L, val fileCount: Int = 0)

data class BookProgress(val trackIndex: Int = 0, val positionMs: Long = 0L)
