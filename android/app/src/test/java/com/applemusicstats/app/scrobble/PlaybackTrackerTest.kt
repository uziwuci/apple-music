package com.applemusicstats.app.scrobble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTrackerTest {

    @Test
    fun `accumulates only during STATE_PLAYING and triggers at 50 percent`() {
        var nextId = 1
        val tracker = PlaybackTracker { "evt-${nextId++}" }
        val song = TrackMetadataSnapshot(
            trackName = "夜に駆ける",
            artistName = "YOASOBI",
            albumName = "THE BOOK",
            durationMs = 200_000L, // threshold = 100s
        )

        assertTrue(tracker.onMetadataChanged(song, 1_000L, 1_700_000_000_000L).isEmpty())
        assertTrue(
            tracker.onPlaybackStateChanged(
                PlaybackStateSnapshot(isPlaying = true, positionMs = 0L),
                1_000L,
                1_700_000_000_000L,
            ).isEmpty(),
        )

        // Play 60s -> pause for 120s -> must NOT accumulate while paused
        assertTrue(tracker.onTick(61_000L, 1_700_000_060_000L).isEmpty())
        assertTrue(
            tracker.onPlaybackStateChanged(
                PlaybackStateSnapshot(isPlaying = false, positionMs = 60_000L),
                61_000L,
                1_700_000_060_000L,
            ).isEmpty(),
        )
        assertTrue(tracker.onTick(181_000L, 1_700_000_180_000L).isEmpty())
        assertEquals(60_000L, tracker.snapshot(true).accumulatedPlayedMs)
        assertFalse(tracker.snapshot(true).hasScrobbledCurrent)

        // Resume and play 40s more -> hits 100s (50%) -> triggers scrobble!
        assertTrue(
            tracker.onPlaybackStateChanged(
                PlaybackStateSnapshot(isPlaying = true, positionMs = 60_000L),
                181_000L,
                1_700_000_180_000L,
            ).isEmpty(),
        )
        val emitted = tracker.onTick(221_000L, 1_700_000_220_000L)
        assertEquals(1, emitted.size)
        assertEquals("evt-1", emitted[0].clientEventId)
        assertEquals("夜に駆ける", emitted[0].trackName)
        assertEquals(100_000L, emitted[0].playedMs)
        assertTrue(tracker.snapshot(true).hasScrobbledCurrent)
    }

    @Test
    fun `caps threshold at 240 seconds for long tracks`() {
        val tracker = PlaybackTracker { "long-1" }
        val longTrack = TrackMetadataSnapshot(
            trackName = "Symphony No. 9",
            artistName = "Orchestra",
            durationMs = 900_000L, // 15 min -> 50% is 450s, capped at 240s
        )
        tracker.onMetadataChanged(longTrack, 0L, 1_700_000_000_000L)
        tracker.onPlaybackStateChanged(PlaybackStateSnapshot(isPlaying = true, positionMs = 0L), 0L, 1_700_000_000_000L)

        assertTrue(tracker.onTick(239_000L, 1_700_000_239_000L).isEmpty())
        val emitted = tracker.onTick(240_000L, 1_700_000_240_000L)
        assertEquals(1, emitted.size)
        assertEquals(240_000L, emitted[0].playedMs)
    }

    @Test
    fun `uses 30 seconds fallback when duration is unavailable`() {
        val tracker = PlaybackTracker { "nodur-1" }
        val track = TrackMetadataSnapshot(
            trackName = "Live Stream Track",
            artistName = "Artist",
            durationMs = 0L,
        )
        tracker.onMetadataChanged(track, 0L, 1_700_000_000_000L)
        tracker.onPlaybackStateChanged(PlaybackStateSnapshot(isPlaying = true, positionMs = 0L), 0L, 1_700_000_000_000L)

        assertTrue(tracker.onTick(29_000L, 1_700_000_029_000L).isEmpty())
        val emitted = tracker.onTick(30_000L, 1_700_000_030_000L)
        assertEquals(1, emitted.size)
    }

    @Test
    fun `single-track repeat resets after position crosses 50 percent and loops under 10 seconds`() {
        var id = 1
        val tracker = PlaybackTracker { "rep-${id++}" }
        val track = TrackMetadataSnapshot(
            trackName = "Idol",
            artistName = "YOASOBI",
            durationMs = 200_000L, // threshold = 100s
        )
        tracker.onMetadataChanged(track, 0L, 1_700_000_000_000L)
        tracker.onPlaybackStateChanged(PlaybackStateSnapshot(isPlaying = true, positionMs = 0L), 0L, 1_700_000_000_000L)

        // First listen crosses 120s (> 50%) and scrobbles once
        val first = tracker.onTick(120_000L, 1_700_000_120_000L)
        assertEquals(1, first.size)
        assertEquals("rep-1", first[0].clientEventId)

        // Song finishes and repeats from position 500ms (< 10s)
        val onLoop = tracker.onPlaybackStateChanged(
            PlaybackStateSnapshot(isPlaying = true, positionMs = 500L),
            200_000L,
            1_700_000_200_000L,
        )
        assertTrue(onLoop.isEmpty())
        assertFalse(tracker.snapshot(true).hasScrobbledCurrent)
        assertEquals(0L, tracker.snapshot(true).accumulatedPlayedMs)

        // Second listen reaches 100s -> triggers second scrobble with fresh UUID & timestamp
        val second = tracker.onTick(300_000L, 1_700_000_300_000L)
        assertEquals(1, second.size)
        assertEquals("rep-2", second[0].clientEventId)
        assertEquals(1_700_000_200_000L, second[0].playedAt)
    }

    @Test
    fun `track switch discards unqualified track and submits qualified unreported track`() {
        var id = 1
        val tracker = PlaybackTracker { "sw-${id++}" }
        val skippedTrack = TrackMetadataSnapshot("Short Skip", "Artist A", durationMs = 200_000L)
        val fullTrack = TrackMetadataSnapshot("Good Song", "Artist B", durationMs = 100_000L)
        val nextTrack = TrackMetadataSnapshot("Next Song", "Artist C", durationMs = 180_000L)

        tracker.onMetadataChanged(skippedTrack, 0L, 1_700_000_000_000L)
        tracker.onPlaybackStateChanged(PlaybackStateSnapshot(isPlaying = true, positionMs = 0L), 0L, 1_700_000_000_000L)
        // Only played 20s out of 200s -> switch must discard
        val afterSkip = tracker.onMetadataChanged(fullTrack, 20_000L, 1_700_000_020_000L)
        assertTrue(afterSkip.isEmpty())

        // Play 60s of 100s song without intermediate tick -> switch must flush and submit!
        val onSwitch = tracker.onMetadataChanged(nextTrack, 80_000L, 1_700_000_080_000L)
        assertEquals(1, onSwitch.size)
        assertEquals("Good Song", onSwitch[0].trackName)
        assertEquals(60_000L, onSwitch[0].playedMs)
    }
}
