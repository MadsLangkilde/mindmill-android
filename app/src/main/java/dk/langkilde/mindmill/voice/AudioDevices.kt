package dk.langkilde.mindmill.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private fun hasMic(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun cleanupEffects(sessionId: Int): List<AudioEffect> = buildList {
    if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.let { it.enabled = true; add(it) }
    if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.let { it.enabled = true; add(it) }
}

@SuppressLint("MissingPermission")
private fun openMic(context: Context, rate: Int, frameSamples: Int): AudioRecord? {
    if (!hasMic(context)) return null
    val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val rec = runCatching {
        AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frameSamples * 2 * 8),
        )
    }.getOrNull() ?: return null
    if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
    return rec
}

/** Text to speech that tells when each utterance has been spoken. */
class Speaker(context: Context, private val onDone: (String) -> Unit, private val onProblem: (String) -> Unit) :
    TextToSpeech.OnInitListener {
    private val main = Handler(Looper.getMainLooper())
    private val tts = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var failed = false
    private val waiting = mutableListOf<Pair<String, String>>()
    private var rate = 1f
    private var locale: Locale = Locale.getDefault()
    private var voiceHint: String? = null
    var usage: Int = AudioAttributes.USAGE_ASSISTANT
        set(value) { field = value; if (ready) applyAttributes() }

    override fun onInit(status: Int) {
        main.post {
            if (status != TextToSpeech.SUCCESS) {
                failed = true
                onProblem("Text to speech isn't available on this phone.")
                waiting.forEach { onDone(it.second) }
                waiting.clear()
                return@post
            }
            ready = true
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { utteranceId?.let { main.post { onDone(it) } } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { utteranceId?.let { main.post { onDone(it) } } }
                override fun onError(utteranceId: String?, errorCode: Int) { utteranceId?.let { main.post { onDone(it) } } }
            })
            applySettings()
            waiting.forEach { (text, id) -> speakNow(text, id) }
            waiting.clear()
        }
    }

    fun configure(rate: Float, locale: Locale, voiceHint: String?) {
        this.rate = rate
        this.locale = locale
        this.voiceHint = voiceHint
        if (ready) applySettings()
    }

    fun speak(text: String, id: String) {
        when {
            failed -> onDone(id)
            !ready -> waiting += text to id
            else -> speakNow(text, id)
        }
    }

    fun stop() {
        waiting.clear()
        if (ready) tts.stop()
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }

    private fun speakNow(text: String, id: String) {
        val r = tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), id)
        if (r != TextToSpeech.SUCCESS) onDone(id)
    }

    private fun applySettings() {
        tts.setSpeechRate(rate)
        if (tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) tts.language = locale
        voiceHint?.lowercase()?.let { hint ->
            runCatching { tts.voices?.firstOrNull { it.locale.language == locale.language && hint in it.name.lowercase() } }
                .getOrNull()?.let { tts.voice = it }
        }
        applyAttributes()
    }

    private fun applyAttributes() {
        tts.setAudioAttributes(
            AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        )
    }
}

/**
 * Watches the microphone while the phone speaks, and calls [onSpeech] when something sounds like the user talking
 * over it. The phone's own voice can come back through the microphone, so this only stops the speech to listen:
 * the recogniser decides whether it was the user. [start] with `strict` after a false alarm.
 */
class BargeInMonitor(private val context: Context, private val onSpeech: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var strict = false
    private var thread: Thread? = null

    fun start(strict: Boolean = false) {
        if (running) return
        running = true
        this.strict = strict
        thread = Thread({ watch() }, "barge-in").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(250)
        thread = null
    }

    private fun watch() {
        val frame = 320
        var rec: AudioRecord? = null
        for (attempt in 0 until 6) {
            rec = openMic(context, 16_000, frame)
            if (rec != null || !running) break
            Thread.sleep(80)
        }
        if (rec == null) { running = false; return }
        val effects = cleanupEffects(rec.audioSessionId)
        val vad = EnergyVad.overSpeech(strict)
        val buf = ShortArray(frame)
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) continue
                if (vad.feed(buf, n)) {
                    running = false
                    main.post(onSpeech)
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { rec.stop() }
            rec.release()
            effects.forEach { it.release() }
        }
    }
}

/** Audio focus for a conversation, and routing to a Bluetooth headset or car while it lasts. */
class AudioRouting(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null
    private var commDeviceSet = false
    private var scoStarted = false

    var routedTo: String? = null
        private set

    fun acquireFocus(onLoss: () -> Unit, onGain: () -> Unit): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onLoss()
                    AudioManager.AUDIOFOCUS_GAIN -> onGain()
                }
            }, main)
            .build()
        focus = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonFocus() {
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
    }

    /** True when a headset or car took the conversation. */
    @Suppress("DEPRECATION")
    fun routeToHeadset(): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            val wanted = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
            val device = am.availableCommunicationDevices.firstOrNull { it.type in wanted } ?: return false
            commDeviceSet = runCatching { am.setCommunicationDevice(device) }.getOrDefault(false)
            if (commDeviceSet) routedTo = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
            return commDeviceSet
        }
        val hasSco = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (!hasSco || !am.isBluetoothScoAvailableOffCall) return false
        runCatching {
            am.startBluetoothSco()
            am.isBluetoothScoOn = true
            scoStarted = true
            routedTo = "Bluetooth"
        }
        return scoStarted
    }

    @Suppress("DEPRECATION")
    fun clearRoute() {
        if (commDeviceSet && Build.VERSION.SDK_INT >= 31) runCatching { am.clearCommunicationDevice() }
        if (scoStarted) runCatching {
            am.isBluetoothScoOn = false
            am.stopBluetoothSco()
        }
        commDeviceSet = false
        scoStarted = false
        routedTo = null
    }
}

/** The phone's half of the keyless engine: recogniser, speech, barge-in, focus and routing. */
class AndroidKeylessDevice(
    private val context: Context,
    private val routeToHeadset: () -> Boolean,
) : KeylessDevice {
    override var events: DeviceEvents? = null
    private var locale: Locale = Locale.getDefault()
    private val routing = AudioRouting(context)
    private val recognizer = ContinuousRecognizer(context, object : ContinuousRecognizer.Listener {
        override fun onPartial(text: String) { events?.partial(text) }
        override fun onFinal(text: String) { events?.heard(text) }
        override fun onNothing() { events?.heardNothing() }
        override fun onLanguage(tag: String) { events?.heardLanguage(tag) }
        override fun onProblem(message: String) { events?.deviceProblem(message) }
    })
    private val speaker = Speaker(context, { events?.utteranceDone(it) }, { events?.deviceProblem(it) })
    private val bargeIn = BargeInMonitor(context) { events?.userStartedTalking() }

    val routedTo: String? get() = routing.routedTo

    override fun configure(rate: Float, locale: Locale, voiceHint: String?) {
        this.locale = locale
        speaker.configure(rate, locale, voiceHint)
    }

    override fun begin() {
        if (!routing.acquireFocus(onLoss = { events?.focusLost() }, onGain = { events?.focusGained() })) {
            events?.deviceProblem("Another app is using audio. Mindmill will talk once it's free.")
        }
        val routed = routeToHeadset() && routing.routeToHeadset()
        speaker.usage = if (routed) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
    }

    override fun finish() {
        bargeIn.stop()
        recognizer.stop()
        speaker.stop()
        routing.abandonFocus()
        routing.clearRoute()
    }

    override fun startListening() {
        bargeIn.stop()
        recognizer.continuous = false
        recognizer.detectLanguages = emptyList()
        recognizer.start(locale)
    }

    override fun startDictating() {
        bargeIn.stop()
        recognizer.continuous = true
        recognizer.detectLanguages = detectLanguages
        recognizer.start(locale)
    }

    /** Languages to tell apart while dictating, when the language follows the phone; empty for a fixed language. */
    var detectLanguages: List<String> = emptyList()

    override fun stopListening() = recognizer.stop()
    override fun speak(text: String, utteranceId: String) = speaker.speak(text, utteranceId)
    override fun stopSpeaking() = speaker.stop()
    override fun startBargeInWatch(strict: Boolean) = bargeIn.start(strict)
    override fun stopBargeInWatch() = bargeIn.stop()
}

/**
 * The API engine's audio: 40 ms frames of 16 kHz PCM from the microphone, 24 kHz PCM from the Mac to the speaker.
 * While it streams, the phone is in communication mode with voice-call playback, the path the platform's echo
 * canceller works on, on the speaker unless a headset or car has the call; [gate] keeps the reply's leftover echo
 * and small noises from reaching the API.
 */
class AndroidApiAudio(private val context: Context) : ApiAudio {
    @Volatile private var streaming = false
    private var micThread: Thread? = null
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var track: AudioTrack? = null
    private var playThread: Thread? = null
    @Volatile private var playing = false
    private val gate = PlaybackGate()
    private val call = CallAudio(context)

    override fun startStreaming(onFrame: (ByteArray) -> Unit) {
        if (streaming) return
        streaming = true
        gate.reset()
        call.enter()
        micThread = Thread({
            val frame = 640
            val rec = openMic(context, 16_000, frame) ?: run { streaming = false; return@Thread }
            val effects = cleanupEffects(rec.audioSessionId)
            val shorts = ShortArray(frame)
            try {
                rec.startRecording()
                while (streaming) {
                    var filled = 0
                    while (filled < frame && streaming) {
                        val n = rec.read(shorts, filled, frame - filled)
                        if (n <= 0) break
                        filled += n
                    }
                    if (filled == 0) continue
                    for (out in gate.process(shorts, filled)) {
                        val bytes = ByteBuffer.allocate(out.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (v in out) bytes.putShort(v)
                        onFrame(bytes.array())
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { rec.stop() }
                rec.release()
                effects.forEach { it.release() }
            }
        }, "voice-mic").apply { start() }
        startPlayer()
    }

    override fun stopStreaming() {
        streaming = false
        micThread?.join(300)
        micThread = null
        stopPlayer()
        gate.reset()
        call.leave()
    }

    override fun play(pcm24k: ByteArray) {
        if (track == null) startPlayer()
        gate.played(pcm24k.size)
        queue.offer(pcm24k)
    }

    override fun clear() {
        queue.clear()
        gate.cleared()
        track?.let { t -> runCatching { t.pause(); t.flush(); t.play() } }
    }

    private fun startPlayer() {
        if (track != null) return
        val rate = 24_000
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            )
            .setBufferSizeInBytes(maxOf(min, rate / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        playing = true
        playThread = Thread({
            while (playing) {
                val chunk = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                runCatching { t.write(chunk, 0, chunk.size) }
            }
        }, "voice-play").apply { start() }
    }

    private fun stopPlayer() {
        playing = false
        playThread?.join(300)
        playThread = null
        queue.clear()
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}

/**
 * Communication mode for the API engine, and the speaker as its output when nothing else has the call: in that
 * mode the phone would otherwise play through the earpiece. A headset or car that [AudioRouting] chose stays.
 */
private class CallAudio(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var previousMode: Int? = null
    private var speakerSet = false
    private var speakerphoneWas: Boolean? = null

    fun enter() {
        if (previousMode != null) return
        previousMode = am.mode
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        if (Build.VERSION.SDK_INT >= 31) {
            val current = am.communicationDevice
            if (current == null || current.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { speaker ->
                    speakerSet = runCatching { am.setCommunicationDevice(speaker) }.getOrDefault(false)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            if (!am.isBluetoothScoOn && !am.isWiredHeadsetOn) {
                speakerphoneWas = am.isSpeakerphoneOn
                am.isSpeakerphoneOn = true
            }
        }
    }

    fun leave() {
        val mode = previousMode ?: return
        previousMode = null
        if (speakerSet && Build.VERSION.SDK_INT >= 31) runCatching { am.clearCommunicationDevice() }
        speakerSet = false
        @Suppress("DEPRECATION")
        speakerphoneWas?.let { was -> runCatching { am.isSpeakerphoneOn = was } }
        speakerphoneWas = null
        runCatching { am.mode = mode }
    }
}
