package dk.langkilde.mindmill.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGateTest {
    private var now = 0L
    private val gate = PlaybackGate(clock = { now })

    private val quiet = ShortArray(640) { ((it % 7) - 3).toShort() }
    private val voice = ShortArray(640) { (if (it % 2 == 0) 6000 else -6000).toShort() }
    /** About -41 dBFS: what leaks past the echo canceller while the reply plays. */
    private val echo = ShortArray(640) { (if (it % 2 == 0) 300 else -300).toShort() }

    private fun ms(n: Int) = n * PlaybackGate.BYTES_PER_MS

    /** Feeds one 40 ms frame and moves the clock on. */
    private fun feed(frame: ShortArray): List<ShortArray> = gate.process(frame).also { now += 40 }

    private fun isSilence(out: List<ShortArray>, size: Int = 640) =
        out.size == 1 && out[0].size == size && out[0].all { it.toInt() == 0 }

    @Test
    fun outsidePlaybackEverythingGoesOut() {
        repeat(5) { assertArrayEquals(quiet, feed(quiet).single()) }
        assertArrayEquals(voice, feed(voice).single())
    }

    @Test
    fun whilePlayingTheMicGoesOutAsSilenceOfTheSameLength() {
        repeat(20) { feed(quiet) }
        gate.played(ms(3000))
        repeat(10) { assertTrue(isSilence(feed(quiet))) }
        repeat(30) { assertTrue(isSilence(feed(echo))) }
        assertTrue(isSilence(gate.process(quiet, 320), size = 320))
    }

    @Test
    fun aShortNoiseDoesNotOpenIt() {
        repeat(20) { feed(quiet) }
        gate.played(ms(5000))
        repeat(4) { assertTrue(isSilence(feed(voice))) }
        repeat(10) { assertTrue(isSilence(feed(quiet))) }
        repeat(4) { assertTrue(isSilence(feed(voice))) }
        repeat(10) { assertTrue(isSilence(feed(quiet))) }
    }

    @Test
    fun sustainedSpeechOpensItWithTheLastStretchOfRealAudioFirst() {
        repeat(20) { feed(quiet) }
        gate.played(ms(5000))
        repeat(5) { assertTrue(isSilence(feed(quiet))) }
        repeat(7) { assertTrue(isSilence(feed(voice))) }
        val flushed = feed(voice)
        assertEquals(10, flushed.size)
        flushed.take(2).forEach { assertArrayEquals(quiet, it) }
        flushed.drop(2).forEach { assertArrayEquals(voice, it) }
        assertArrayEquals(voice, feed(voice).single())
        assertArrayEquals(quiet, feed(quiet).single())
    }

    @Test
    fun theDipBetweenSyllablesDoesNotResetTheRun() {
        repeat(20) { feed(quiet) }
        gate.played(ms(5000))
        val speech = listOf(voice, voice, voice, quiet, voice, voice, quiet, voice, voice, voice)
        val outs = speech.map { feed(it) }
        assertTrue(outs.any { it.size > 1 })
    }

    @Test
    fun itClosesAgainWhenNoSpeechFollows() {
        repeat(20) { feed(quiet) }
        gate.played(ms(10_000))
        repeat(8) { feed(voice) }
        assertArrayEquals(quiet, feed(quiet).single())
        repeat(40) { feed(quiet) }
        assertTrue(isSilence(feed(quiet)))
    }

    @Test
    fun playbackLastsWhatWasQueuedPlusTheEchoTail() {
        now = 1_000
        gate.played(ms(500))
        now = 1_100
        gate.played(ms(500))
        now = 2_399
        assertTrue(isSilence(gate.process(quiet)))
        now = 2_400
        assertArrayEquals(quiet, gate.process(quiet).single())
    }

    @Test
    fun clearingKeepsOnlyAShortTail() {
        gate.played(ms(5000))
        now = 1_000
        gate.cleared()
        now = 1_100
        assertTrue(isSilence(gate.process(quiet)))
        now = 1_150
        assertArrayEquals(quiet, gate.process(quiet).single())
    }

    @Test
    fun clearingWhenNothingPlaysChangesNothing() {
        now = 5_000
        gate.cleared()
        assertArrayEquals(quiet, gate.process(quiet).single())
    }
}
