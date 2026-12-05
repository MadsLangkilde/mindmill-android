package dk.langkilde.mindmill.voice

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A plain energy voice detector for barge-in: speech is a run of frames clearly louder than the room's noise floor
 * (which it learns as it goes), held for a short while so a cough or a clink doesn't count.
 */
class EnergyVad(
    private val frameMs: Int = 20,
    private val holdMs: Int = 180,
    private val marginDb: Double = 12.0,
    private val minDb: Double = -45.0,
    private val warmupMs: Int = 250,
    /** A quieter stretch this short inside a run, the dip between syllables, keeps the run going. */
    private val gapMs: Int = 0,
) {
    private var floorDb = -60.0
    private var loudMs = 0
    private var quietMs = 0
    private var elapsedMs = 0

    fun reset() {
        loudMs = 0
        quietMs = 0
        elapsedMs = 0
    }

    /** Feeds one frame of 16-bit PCM; true once the user is talking. */
    fun feed(samples: ShortArray, count: Int = samples.size): Boolean {
        val db = levelDb(samples, count)
        elapsedMs += frameMs
        val threshold = max(minDb, floorDb + marginDb)
        if (db > threshold && elapsedMs > warmupMs) {
            loudMs += frameMs
            quietMs = 0
        } else if (loudMs > 0 && quietMs + frameMs <= gapMs) {
            quietMs += frameMs
        } else {
            loudMs = 0
            quietMs = 0
            floorDb = if (db < floorDb) db else floorDb * 0.95 + db * 0.05
        }
        return loudMs >= holdMs
    }

    companion object {
        /**
         * For the user talking over the phone's own speech, which may come back through the microphone: longer and
         * louder than a word of echo, with room for the dips between syllables; [strict] after a false alarm.
         */
        fun overSpeech(strict: Boolean = false): EnergyVad = if (strict) {
            EnergyVad(frameMs = 20, holdMs = 560, marginDb = 20.0, minDb = -36.0, warmupMs = 300, gapMs = 100)
        } else {
            EnergyVad(frameMs = 20, holdMs = 340, marginDb = 15.0, minDb = -42.0, warmupMs = 300, gapMs = 80)
        }

        fun levelDb(samples: ShortArray, count: Int = samples.size): Double {
            if (count <= 0) return -96.0
            var sum = 0.0
            for (i in 0 until count) {
                val s = samples[i] / 32768.0
                sum += s * s
            }
            val rms = sqrt(sum / count)
            return if (rms <= 1e-6) -96.0 else 20 * log10(rms)
        }
    }
}
