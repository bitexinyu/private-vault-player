package com.privatevault.player.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlePairingTest {

    private fun media(dir: String?, base: String) = SubtitlePairingInput(dir, base)
    private fun sub(dir: String?, base: String) = SubtitlePairingInput(dir, base)

    @Test
    fun sameDirectory_sameBaseName_pairsCaseInsensitively() {
        val result = SubtitlePairing.pair(
            media = listOf(media("primary:Movies", "Movie")),
            subtitles = listOf(sub("primary:Movies", "movie")),
        )
        assertEquals(mapOf(0 to listOf(0)), result.mediaSubtitles)
        assertEquals(0, result.skippedSubtitleCount)
    }

    @Test
    fun differentDirectories_withSameBaseName_pairOnlyWithinOwnDirectory() {
        val result = SubtitlePairing.pair(
            media = listOf(
                media("primary:Movies/a", "movie"),
                media("primary:Movies/b", "movie"),
            ),
            subtitles = listOf(
                sub("primary:Movies/b", "movie"),
                sub("primary:Movies/a", "movie"),
            ),
        )
        assertEquals(listOf(1), result.mediaSubtitles[0])
        assertEquals(listOf(0), result.mediaSubtitles[1])
        assertEquals(0, result.skippedSubtitleCount)
    }

    @Test
    fun differentDirectory_subtitleIsNotAttachedToOtherDirectoryMedia() {
        val result = SubtitlePairing.pair(
            media = listOf(media("dir-a", "clip")),
            subtitles = listOf(sub("dir-b", "clip")),
        )
        assertTrue(result.mediaSubtitles.isEmpty())
        assertEquals(1, result.skippedSubtitleCount)
    }

    @Test
    fun duplicateMediaInSameDirectory_isAmbiguousAndSubtitleSkipped() {
        val result = SubtitlePairing.pair(
            media = listOf(
                media("dir-a", "clip"),
                media("dir-a", "clip"),
            ),
            subtitles = listOf(sub("dir-a", "clip")),
        )
        assertTrue(result.mediaSubtitles.isEmpty())
        assertEquals(1, result.skippedSubtitleCount)
    }

    @Test
    fun unknownSubtitleDirectory_matchesOnlyWhenWholeBatchBaseNameIsUnique() {
        val unique = SubtitlePairing.pair(
            media = listOf(media("dir-a", "clip")),
            subtitles = listOf(sub(null, "clip")),
        )
        assertEquals(listOf(0), unique.mediaSubtitles[0])
        assertEquals(0, unique.skippedSubtitleCount)

        val ambiguous = SubtitlePairing.pair(
            media = listOf(
                media("dir-a", "clip"),
                media("dir-b", "clip"),
            ),
            subtitles = listOf(sub(null, "clip")),
        )
        assertTrue(ambiguous.mediaSubtitles.isEmpty())
        assertEquals(1, ambiguous.skippedSubtitleCount)
    }

    @Test
    fun unpairedSubtitlesAreCounted_andMultipleSubtitlesCanAttachToSameMedia() {
        val result = SubtitlePairing.pair(
            media = listOf(media("dir-a", "clip")),
            subtitles = listOf(
                sub("dir-a", "clip"),
                sub("dir-a", "clip"),
                sub("dir-a", "other"),
            ),
        )
        assertEquals(listOf(0, 1), result.mediaSubtitles[0])
        assertEquals(1, result.skippedSubtitleCount)
    }
}
