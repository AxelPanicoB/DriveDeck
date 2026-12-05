package dev.caraalink.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicResumeTest {
    private val spotify = "com.spotify.music"
    private val youtube = "com.google.android.youtube"
    private val ytMusic = "com.google.android.apps.youtube.music"

    /** Runs [states] one second apart; returns what got resumed and when (index). */
    private fun run(vararg states: Map<String, Boolean>): List<Pair<Int, String>> {
        val logic = MusicResume.Logic()
        return states.mapIndexedNotNull { i, s -> logic.step(s, 10_000L + i * 1_000L)?.let { i to it } }
    }

    @Test fun videoThenClosed_resumesMusic() {
        val r = run(
            mapOf(spotify to true),
            mapOf(spotify to false, youtube to true),
            mapOf(spotify to false, youtube to true),
            mapOf(spotify to false), // video closed: session gone
            mapOf(spotify to false),
            mapOf(spotify to false),
            mapOf(spotify to false),
        )
        assertEquals(listOf(5 to spotify), r)
    }

    @Test fun musicPausesASecondBeforeVideoShows() {
        val r = run(
            mapOf(spotify to true),
            mapOf(spotify to false),
            mapOf(spotify to false, youtube to true),
            mapOf(spotify to false, youtube to false),
            mapOf(spotify to false, youtube to false),
            mapOf(spotify to false, youtube to false),
        )
        assertEquals(listOf(5 to spotify), r)
    }

    @Test fun pausedByHand_neverResumed() {
        val r = run(
            mapOf(spotify to true),
            mapOf(spotify to false),
            mapOf(spotify to false),
            mapOf(spotify to false),
            mapOf(spotify to false),
            mapOf(spotify to false, youtube to true), // a video much later: not what paused it
            mapOf(spotify to false),
            mapOf(spotify to false),
            mapOf(spotify to false),
        )
        assertEquals(emptyList<Pair<Int, String>>(), r)
    }

    @Test fun switchedToAnotherMusicApp_leftAlone() {
        val r = run(
            mapOf(spotify to true),
            mapOf(spotify to false, ytMusic to true),
            mapOf(spotify to false, ytMusic to false),
            mapOf(spotify to false, ytMusic to false),
            mapOf(spotify to false, ytMusic to false),
        )
        assertEquals(emptyList<Pair<Int, String>>(), r)
    }

    @Test fun driverPlaysMusicAgainDuringVideo_noDoubleResume() {
        val r = run(
            mapOf(spotify to true),
            mapOf(spotify to false, youtube to true),
            mapOf(spotify to true, youtube to false),
            mapOf(spotify to true),
            mapOf(spotify to true),
            mapOf(spotify to true),
        )
        assertEquals(emptyList<Pair<Int, String>>(), r)
    }

    @Test fun firstLookDoesNotCountAsChange() {
        val logic = MusicResume.Logic()
        assertNull(logic.step(mapOf(spotify to false, youtube to true), 0))
        assertNull(logic.step(mapOf(spotify to false), 1_000))
        assertNull(logic.step(mapOf(spotify to false), 2_000))
        assertNull(logic.step(mapOf(spotify to false), 3_000))
        assertNull(logic.step(mapOf(spotify to false), 4_000))
    }
}
