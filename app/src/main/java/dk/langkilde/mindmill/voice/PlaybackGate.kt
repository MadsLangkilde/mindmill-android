package dk.langkilde.mindmill.voice

/**
 * Keeps the phone's own playback out of what the voice API hears. While a reply plays, and for an echo tail after
 * it, the microphone goes out as silence of the same length, so the API neither hears itself nor stops for a clink
 * or a cough. When the user clearly talks over the reply, the last [preRollMs] of real audio goes out first, so the
 * start of what they said isn't lost, and real audio follows; the API's own detector then hears speech and stops.
 * A run that turns out not to be speech closes again after [closeAfterQuietMs] without any.
 *
 * [played] and [cleared] come from the player's side, [process] from the microphone's thread.
 */
class PlaybackGate(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val frameMs: Int = 40,
    private val tailMs: Long = 400,
    private val clearedTailMs: Long = 150,
    private val preRollMs: Int = 400,
    private val closeAfterQuietMs: Long = 1_200,
) {
    private val vad = EnergyVad(frameMs = frameMs, holdMs = HOLD_MS, marginDb = MARGIN_DB, minDb = MIN_DB, warmupMs = 0, gapMs = GAP_MS)
    private val preRoll = ArrayDeque<ShortArray>()
    private var playingUntil = Long.MIN_VALUE
    private var quietAt = Long.MIN_VALUE
    private var gating = false
    private var open = false
    private var lastSpeech = Long.MIN_VALUE

    /** Audio of [bytes] (24 kHz 16-bit mono) was queued to play. */
    @Synchronized
    fun played(bytes: Int) {
        val now = clock()
        playingUntil = maxOf(now, playingUntil) + bytes / BYTES_PER_MS
        quietAt = playingUntil + tailMs
    }

    /** Playback was cut off: what's left of it in the air dies out within [clearedTailMs]. */
    @Synchronized
    fun cleared() {
        val now = clock()
        playingUntil = now
        quietAt = minOf(quietAt, now + clearedTailMs)
    }

    @Synchronized
    fun reset() {
        playingUntil = Long.MIN_VALUE
        quietAt = Long.MIN_VALUE
        endGating()
        vad.reset()
    }

    /** One microphone frame in; the frames to send out, in order. */
    @Synchronized
    fun process(frame: ShortArray, count: Int = frame.size): List<ShortArray> {
        val now = clock()
        val real = frame.copyOf(count)
        val playing = now < quietAt
        if (playing && !gating) {
            gating = true
            vad.reset()
        }
        val speech = vad.feed(real, count)
        if (!playing) {
            if (gating) endGating()
            return listOf(real)
        }
        if (speech) lastSpeech = now
        if (open) {
            if (now - lastSpeech < closeAfterQuietMs) return listOf(real)
            open = false
            vad.reset()
        }
        preRoll.addLast(real)
        while (preRoll.size > maxOf(1, preRollMs / frameMs)) preRoll.removeFirst()
        if (speech) {
            open = true
            return preRoll.toList().also { preRoll.clear() }
        }
        return listOf(ShortArray(count))
    }

    private fun endGating() {
        gating = false
        open = false
        preRoll.clear()
    }

    companion object {
        const val BYTES_PER_MS = 48
        /** Speech over the reply: this loud at least, held this long with only syllable-sized dips. */
        const val MIN_DB = -36.0
        const val MARGIN_DB = 18.0
        const val HOLD_MS = 320
        const val GAP_MS = 80
    }
}
