package com.patchscratch.novelnotifier

import android.content.Context
import android.content.SharedPreferences
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Full-featured TTS controller with three engines and Voice Aloud /
 * Moon+ Reader style controls. State flows drive the reader's control bar;
 * the spoken paragraph rides along for highlight.
 *
 * v3.4 Moon+ parity: the playback unit is a CHUNK, not a paragraph —
 * "Divide content by" (comma / period / paragraph / page, pref tts_divide)
 * decides how the paragraph list is cut into utterances; sentence-level
 * prev/next, page jumps, a speaking interval between chunks, user chars
 * filters (regex replace before the engine sees the text), pitch and
 * volume, a stop-after-N-minutes timer with pause-or-stop end behavior,
 * and a "no cross-app communication" switch that suppresses the media
 * session/notification (Moon+'s "Disable AutoFocus communication").
 *
 * Engines:
 * - ANDROID: the system's TextToSpeech (Google TTS reads Japanese natively;
 *   zero download, instant start, decent quality). This is the DEFAULT.
 *   Pitch via setPitch, volume via the utterance KEY_PARAM_VOLUME bundle.
 * - KOKORO: neural Sherpa-ONNX + Kokoro multi-lang (English only for now;
 *   higher quality than system TTS, ~140MB model download). Volume rides
 *   the AudioTrack; pitch is not supported by the model.
 * - CLOUD: OpenAI-compatible /audio/speech endpoint (both languages,
 *   best quality, costs per chapter — bring your own key).
 *
 * Pause/resume: Android TTS has no native pause, so we stop and re-speak
 * the current chunk (it's fast). Kokoro stops the AudioTrack and
 * re-synthesizes. Speed/pitch changes restart the current chunk — standard
 * behavior in the reference apps.
 */
object TtsController {

    enum class Engine { ANDROID, KOKORO, CLOUD }
    enum class State { IDLE, PLAYING, PAUSED, DONE }
    enum class DivideBy { COMMA, PERIOD, PARAGRAPH, PAGE }

    /** One utterance: the text to speak and the paragraph it came from. */
    data class TtsChunk(val paragraph: Int, val text: String)

    data class TtsState(
        val state: State = State.IDLE,
        val paragraph: Int = -1,
        val total: Int = 0,
        val engine: Engine = Engine.ANDROID,
        val speed: Float = 1.0f,
        /** Utterance cursor (the "divide content by" unit). */
        val chunk: Int = -1,
        val chunkTotal: Int = 0,
        val pitch: Float = 1.0f,
        val volume: Float = 1.0f
    )

    private val _state = MutableStateFlow(TtsState())
    val state: StateFlow<TtsState> = _state

    /**
     * Sleep timer ("stop TTS after N minutes"): ms remaining, null = off.
     * Counts down even while paused (it is a wall-clock bedtime, not a
     * playback budget); at zero it PAUSES or STOPS per pref tts_sleep_end
     * (Moon+'s trailing cog — default pause keeps the position overnight).
     */
    private val _sleepRemainingMs = MutableStateFlow<Long?>(null)
    val sleepRemainingMs: StateFlow<Long?> = _sleepRemainingMs
    private var sleepJob: Job? = null

    /** What the media notification shows ("series · chapter"). */
    var nowPlayingTitle: String = ""
        private set

    private var paragraphs: List<String> = emptyList()
    private var chunks: List<TtsChunk> = emptyList()
    /** Chunk indexes where a new ~page begins (for the page jump buttons). */
    private var pageStarts: List<Int> = emptyList()
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var prefs: SharedPreferences? = null

    /** Compiled tts_char_filters — (regex, replacement) pairs. */
    @Volatile private var compiledFilters: List<Pair<Regex, String>> = emptyList()

    // --- engine: Android TextToSpeech ------------------------------------------------
    private var androidTts: TextToSpeech? = null
    private var ttsReady = false

    /** Consecutive engine errors (offline voice-data loss → pause, see onError). */
    private var consecutiveEngineErrors = 0

    // --- lifecycle -----------------------------------------------------------------------

    fun initialize(context: Context) {
        if (androidTts == null) {
            prefs = context.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
            val ctx = context.applicationContext
            androidTts = TextToSpeech(ctx) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    // Default to Japanese; the reader text drives the actual language
                    androidTts?.language = Locale.JAPANESE
                    DebugLog.log("TTS", "Android TTS ready")
                } else {
                    DebugLog.log("TTS", "Android TTS init FAILED")
                }
            }
            scope = CoroutineScope(Dispatchers.Default)
        }
    }

    private fun engineFromPrefs(): Engine = when (prefs?.getString("tts_engine", "ANDROID")) {
        "KOKORO" -> Engine.KOKORO
        "CLOUD" -> Engine.CLOUD
        else -> Engine.ANDROID
    }

    private fun speedFromPrefs(): Float =
        prefs?.getString("tts_speed", "1.0")?.toFloatOrNull() ?: 1.0f

    private fun pitchFromPrefs(): Float =
        prefs?.getFloat("tts_pitch", 1.0f) ?: 1.0f

    private fun volumeFromPrefs(): Float =
        prefs?.getFloat("tts_volume", 1.0f) ?: 1.0f

    fun divideByFromPrefs(): DivideBy = when (prefs?.getString("tts_divide", "PERIOD")) {
        "COMMA" -> DivideBy.COMMA
        "PARAGRAPH" -> DivideBy.PARAGRAPH
        "PAGE" -> DivideBy.PAGE
        else -> DivideBy.PERIOD
    }

    private fun intervalFromPrefs(): Long =
        (prefs?.getInt("tts_interval_ms", 0) ?: 0).coerceIn(0, 10_000).toLong()

    private fun sleepEndIsStop(): Boolean =
        prefs?.getString("tts_sleep_end", "PAUSE") == "STOP"

    private fun crossAppSuppressed(): Boolean =
        prefs?.getBoolean("tts_no_cross_app", false) ?: false

    // --- chunk building (Moon+ "divide content by") -------------------------------------

    /**
     * Cut the paragraph list into utterances. Delimiters keep their text
     * (lookbehind split) so engines still hear the pause punctuation.
     * PAGE groups consecutive paragraphs into ~one screenful chunks
     * (~900 chars — our reader is a scrolling Column, so a literal page
     * unit doesn't exist; this is the closest faithful grouping).
     */
    internal fun buildChunks(paragraphList: List<String>, divideBy: DivideBy): List<TtsChunk> {
        val out = mutableListOf<TtsChunk>()
        when (divideBy) {
            DivideBy.PARAGRAPH -> paragraphList.forEachIndexed { i, p ->
                out.add(TtsChunk(i, p))
            }
            DivideBy.PAGE -> {
                val buf = StringBuilder()
                var bufPara = 0
                var started = false
                paragraphList.forEachIndexed { i, p ->
                    if (!started) { bufPara = i; started = true }
                    buf.append(p).append('\n')
                    if (buf.length >= 900) {
                        out.add(TtsChunk(bufPara, buf.toString().trim()))
                        buf.setLength(0); started = false
                    }
                }
                if (started && buf.isNotBlank()) out.add(TtsChunk(bufPara, buf.toString().trim()))
            }
            DivideBy.COMMA -> paragraphList.forEachIndexed { i, p ->
                splitKeep(p, Regex("(?<=[,、，;；])\\s*")).forEach { out.add(TtsChunk(i, it)) }
            }
            DivideBy.PERIOD -> paragraphList.forEachIndexed { i, p ->
                splitKeep(p, Regex("(?<=[.。！？!?…])\\s*")).forEach { out.add(TtsChunk(i, it)) }
            }
        }
        return out.filter { it.text.isNotBlank() }
    }

    private fun splitKeep(text: String, delimiter: Regex): List<String> =
        text.split(delimiter).map { it.trim() }.filter { it.isNotEmpty() }

    /** Chunk indexes where a new ~page starts (used by the page jump buttons). */
    private fun computePageStarts(chunkList: List<TtsChunk>): List<Int> {
        val starts = mutableListOf(0)
        var acc = 0
        chunkList.forEachIndexed { i, c ->
            acc += c.text.length
            if (acc >= 900 && i < chunkList.lastIndex) {
                starts.add(i + 1); acc = 0
            }
        }
        return starts
    }

    // --- chars filters --------------------------------------------------------------------

    /** Re-read + compile the tts_char_filters pref (JSON [{f,t},…]). */
    fun refreshFilters() {
        val json = prefs?.getString("tts_char_filters", null)
        val list = mutableListOf<Pair<Regex, String>>()
        if (!json.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val f = o.optString("f"); val t = o.optString("t")
                    if (f.isNotBlank()) list.add(Regex(f) to t)
                }
            }
        }
        compiledFilters = list
    }

    /** Apply the user's chars filters (Moon+ TTS chars filters: regex replace). */
    internal fun applyFilters(text: String): String =
        compiledFilters.fold(text) { acc, (re, rep) -> re.replace(acc, rep) }

    // --- playback control -----------------------------------------------------------------

    /**
     * Start speaking from [startIndex] (a PARAGRAPH index — mapped to the
     * first chunk of that paragraph). [paragraphList] is whatever the
     * reader's layout shows (JP, EN, or both — the caller decides).
     * [title] rides the media notification ("series · chapter").
     */
    fun start(context: Context, paragraphList: List<String>, startIndex: Int = 0, title: String = "") {
        stop()
        if (paragraphList.isEmpty()) return
        initialize(context)

        paragraphs = paragraphList
        nowPlayingTitle = title
        refreshFilters()
        rebuildChunks()
        if (chunks.isEmpty()) {
            // Nothing speakable (image-only chapters synthesize blank
            // paragraphs; every chunk filters out) — a dead PLAYING panel
            // with "1 / 0" helps nobody.
            DebugLog.log("TTS", "start: no speakable chunks (${paragraphList.size} paragraphs) — not starting")
            stop()
            return
        }
        val engine = engineFromPrefs()
        val startChunk = chunks.indexOfFirst { it.paragraph >= startIndex }.let {
            if (it < 0) 0 else it
        }
        _state.value = TtsState(
            state = State.PLAYING,
            paragraph = chunks.getOrNull(startChunk)?.paragraph ?: startIndex,
            total = paragraphList.size,
            engine = engine,
            speed = speedFromPrefs(),
            chunk = startChunk,
            chunkTotal = chunks.size,
            pitch = pitchFromPrefs(),
            volume = volumeFromPrefs()
        )
        if (crossAppSuppressed()) TtsMedia.release() else TtsMedia.attach(context, title)
        playCurrent(context)
    }

    private fun rebuildChunks() {
        chunks = buildChunks(paragraphs, divideByFromPrefs())
        pageStarts = computePageStarts(chunks)
    }

    /**
     * Sleep timer: [minutes] <= 0 cancels. Counts down even while paused
     * (it is a wall-clock bedtime, not a playback budget) but only acts
     * when actually PLAYING; a full stop() clears it.
     */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _sleepRemainingMs.value = null
            return
        }
        _sleepRemainingMs.value = minutes * 60_000L
        sleepJob = scope?.launch(Dispatchers.Default) {
            val deadline = System.currentTimeMillis() + minutes * 60_000L
            while (true) {
                delay(1_000)
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                _sleepRemainingMs.value = left
            }
            _sleepRemainingMs.value = null
            if (_state.value.state == State.PLAYING) {
                if (sleepEndIsStop()) {
                    DebugLog.log("TTS", "sleep timer fired — STOP at chunk ${_state.value.chunk}")
                    stop()
                } else {
                    DebugLog.log("TTS", "sleep timer fired — paused at chunk ${_state.value.chunk}")
                    pause()
                }
            }
        }
    }

    /** Milliseconds → "12:34" / "1:02:03" for the bar chip. */
    fun formatSleep(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Pause: stop playback, remember position. */
    fun pause() {
        if (_state.value.state != State.PLAYING) return
        job?.cancel()
        stopEngine()
        _state.value = _state.value.copy(state = State.PAUSED)
    }

    /** Resume: re-speak the current chunk. */
    fun resume(context: Context) {
        if (_state.value.state != State.PAUSED) return
        _state.value = _state.value.copy(state = State.PLAYING)
        playCurrent(context)
    }

    /** Stop and reset to IDLE. */
    fun stop() {
        job?.cancel()
        job = null
        sleepJob?.cancel()
        sleepJob = null
        _sleepRemainingMs.value = null
        stopEngine()
        _state.value = TtsState()   // resets to IDLE, paragraph = -1
    }

    /** Skip to the next chunk (wraps to done at the end). */
    fun next(context: Context) {
        val s = _state.value
        if (s.state !in listOf(State.PLAYING, State.PAUSED)) return
        val nextIdx = s.chunk + 1
        if (nextIdx >= s.chunkTotal) {
            stop()
            _state.value = _state.value.copy(state = State.DONE)
            return
        }
        seekChunk(nextIdx, s.state == State.PLAYING, context)
    }

    /** Skip to the previous chunk (stops at 0). */
    fun prev(context: Context) {
        val s = _state.value
        if (s.state !in listOf(State.PLAYING, State.PAUSED)) return
        val prevIdx = (s.chunk - 1).coerceAtLeast(0)
        seekChunk(prevIdx, s.state == State.PLAYING, context)
    }

    /**
     * Jump one page of chunks in [dir] (+1/-1) — the Moon+ page buttons.
     * Page boundaries are the ~screenful groups computed at start.
     */
    fun pageSeek(context: Context, dir: Int) {
        val s = _state.value
        if (s.state !in listOf(State.PLAYING, State.PAUSED)) return
        if (pageStarts.isEmpty()) return
        val cur = pageStarts.indexOfLast { it <= s.chunk }
        val target = (cur + dir).coerceIn(0, pageStarts.lastIndex)
        seekChunk(pageStarts[target], s.state == State.PLAYING, context)
    }

    /** Tap a paragraph to jump there and play (maps to its first chunk). */
    fun seekTo(context: Context, index: Int) {
        if (chunks.isEmpty()) return
        val c = chunks.indexOfFirst { it.paragraph >= index }.let { if (it < 0) chunks.lastIndex else it }
        seekChunk(c, true, context)
    }

    private fun seekChunk(chunkIndex: Int, wasPlaying: Boolean, context: Context) {
        val c = chunks.getOrNull(chunkIndex) ?: return
        _state.value = _state.value.copy(
            chunk = chunkIndex, paragraph = c.paragraph,
            state = if (wasPlaying) State.PLAYING else _state.value.state
        )
        if (wasPlaying) {
            stopEngine()
            playCurrent(context)
        }
    }

    /** Change speed live — restarts the current chunk at the new rate. */
    fun setSpeed(context: Context, rate: Float) {
        prefs?.edit()?.putString("tts_speed", rate.toString())?.apply()
        _state.value = _state.value.copy(speed = rate)
        if (_state.value.state == State.PLAYING) {
            stopEngine()
            playCurrent(context)
        }
    }

    /**
     * Change pitch (Android engine only — Kokoro/cloud models have no
     * pitch parameter). Restart so the running utterance picks it up.
     */
    fun setPitch(context: Context, pitch: Float) {
        prefs?.edit()?.putFloat("tts_pitch", pitch)?.apply()
        _state.value = _state.value.copy(pitch = pitch)
        if (_state.value.state == State.PLAYING && _state.value.engine == Engine.ANDROID) {
            stopEngine()
            playCurrent(context)
        }
    }

    /**
     * Change volume live. Kokoro/cloud apply on the AudioTrack instantly;
     * Android TTS reads the value when the next utterance starts, so a
     * restart re-speaks the current chunk at the new level.
     */
    fun setVolume(context: Context, volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        prefs?.edit()?.putFloat("tts_volume", v)?.apply()
        TtsEngine.setVolume(v)
        _state.value = _state.value.copy(volume = v)
        if (_state.value.state == State.PLAYING && _state.value.engine == Engine.ANDROID) {
            stopEngine()
            playCurrent(context)
        }
    }

    /**
     * Change "divide content by" — rebuilding the chunk list from the
     * paragraph list keeps the spoken position (the current PARAGRAPH
     * maps to the first chunk of the new division).
     */
    fun setDivide(context: Context, divideBy: DivideBy) {
        prefs?.edit()?.putString("tts_divide", divideBy.name)?.apply()
        val s = _state.value
        if (s.state in listOf(State.PLAYING, State.PAUSED) && paragraphs.isNotEmpty()) {
            val para = chunks.getOrNull(s.chunk)?.paragraph ?: 0
            rebuildChunks()
            val c = chunks.indexOfFirst { it.paragraph >= para }.let { if (it < 0) 0 else it }
            _state.value = _state.value.copy(
                chunk = c, paragraph = chunks.getOrNull(c)?.paragraph ?: para, chunkTotal = chunks.size
            )
            if (s.state == State.PLAYING) {
                stopEngine()
                playCurrent(context)
            }
        }
    }

    /**
     * Cross-app communication switch (Moon+ "Disable AutoFocus
     * communication with other apps"): our equivalent suppresses the
     * media session + shade notification so nothing is published to
     * other apps while speaking. Turning it back on re-attaches live.
     */
    fun setCrossApp(context: Context, enabled: Boolean) {
        prefs?.edit()?.putBoolean("tts_no_cross_app", !enabled)?.apply()
        if (!enabled) {
            TtsMedia.release()
        } else if (_state.value.state in listOf(State.PLAYING, State.PAUSED)) {
            TtsMedia.attach(context, nowPlayingTitle)
        }
    }

    /** Toggle play/pause. */
    fun togglePlayPause(context: Context) {
        when (_state.value.state) {
            State.PLAYING -> pause()
            State.PAUSED -> resume(context)
            State.IDLE, State.DONE -> { /* caller should call start() */ }
        }
    }

    // --- engine dispatch --------------------------------------------------------------------

    private fun playCurrent(context: Context) {
        val index = _state.value.chunk
        val raw = chunks.getOrNull(index)?.text?.trim() ?: return
        val text = applyFilters(raw)
        if (text.isBlank()) {
            // Skip blank chunks automatically
            if (index < chunks.lastIndex) {
                seekChunk(index + 1, true, context)
            } else {
                stop()
                _state.value = _state.value.copy(state = State.DONE)
            }
            return
        }

        job = scope?.launch(Dispatchers.Default) {
            when (_state.value.engine) {
                Engine.ANDROID -> playAndroid(text)
                Engine.KOKORO -> playKokoro(context, text)
                Engine.CLOUD -> playCloud(context, text)
            }
        }
    }

    private fun stopEngine() {
        try { androidTts?.stop() } catch (_: Exception) {}
        try { TtsEngine.stop() } catch (_: Exception) {}
    }

    // --- engine: Android TTS -------------------------------------------------------------------

    /** Kana (incl. half-width) or CJK ideographs → treat the text as Japanese. */
    private fun hasJapanese(text: String): Boolean =
        text.any { it.code in 0x3040..0x30FF || it.code in 0xFF66..0xFF9D || it.code in 0x4E00..0x9FAF }

    private suspend fun playAndroid(text: String) {
        // Wait for TTS init — can take 500-2000ms on first launch.
        // Poll with generous timeout; speech quality is worth the wait.
        var waited = 0
        while (!ttsReady && waited < 5_000) {
            delay(250)
            waited += 250
        }
        if (!ttsReady) {
            DebugLog.log("TTS", "Android TTS not ready after 5s — giving up")
            return
        }
        val tts = androidTts ?: return
        val s = _state.value

        // Detect language from the text (Japanese chars → ja, else en)
        tts.language = if (hasJapanese(text)) Locale.JAPANESE else Locale.US
        tts.setSpeechRate(s.speed)
        tts.setPitch(s.pitch)

        val utteranceId = "chunk_${s.chunk}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId && _state.value.state == State.PLAYING) {
                    consecutiveEngineErrors = 0
                    advanceAfterChunk()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                DebugLog.log("TTS", "Android TTS error for $id")
                // Offline with no installed voice data the engine errors on
                // EVERY chunk — advancing would race the chapter in
                // silence. A few strikes → pause with a hint instead.
                consecutiveEngineErrors++
                if (consecutiveEngineErrors >= 3) {
                    DebugLog.log("TTS", "engine failing repeatedly — pausing")
                    pause()
                } else {
                    advanceAfterChunk() // don't stall on one bad chunk
                }
            }
        })

        // KEY_PARAM_VOLUME applies the panel's volume slider at the
        // utterance level (the standard engine-supported way).
        val params = android.os.Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, _state.value.volume)
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        // Note: speak() is async — the onDone callback drives advancement.
        // We don't need to suspend here; the coroutine completes immediately.
    }

    // --- engine: Kokoro (Sherpa-ONNX) --------------------------------------------------------

    private suspend fun playKokoro(context: Context, text: String) {
        // kokoro-multi-lang-v1_1 is an EN(+zh) model — feeding it kana/kanji
        // makes the English phonemizer describe each character aloud
        // ("Japanese letter, Japanese letter…"). Japanese chunks route to
        // the system engine (Google TTS reads JP natively; Kokoro is the EN
        // voice by design). Mixed JP+EN layouts therefore alternate engines
        // per chunk.
        if (hasJapanese(text)) {
            DebugLog.log("TTS", "Kokoro: Japanese chunk → system TTS")
            playAndroid(text)
            return
        }
        if (!TtsEngine.isModelReady(context)) {
            DebugLog.log("TTS", "Kokoro model not ready — falling back to Android TTS")
            playAndroid(text)
            return
        }
        val speed = _state.value.speed
        val voiceId = prefs?.getInt("tts_voice", 0) ?: 0

        // NB: generateSingle returns a plain Boolean — truth-check it.
        // (An earlier `!= null` compared a non-null Boolean and was always
        // true, swallowing failures: the reader raced through the chapter
        // in silence instead of falling back to system TTS.)
        val spoken = TtsEngine.generateSingle(context, text, voiceId, speed)
        if (spoken) {
            if (_state.value.state == State.PLAYING) {
                advanceAfterChunk()
            }
        } else {
            // Generation failed — try Android as fallback
            DebugLog.log("TTS", "Kokoro generation failed — Android fallback")
            playAndroid(text)
        }
    }

    // --- engine: Cloud API ---------------------------------------------------------------------

    private suspend fun playCloud(context: Context, text: String) {
        val p = prefs ?: return
        val key = p.getString("xlate_key", "").orEmpty()
        if (key.isBlank()) {
            playAndroid(text)
            return
        }
        val voice = if (hasJapanese(text)) "onyx" else "alloy"   // OpenAI voice names as defaults
        val model = p.getString("tts_cloud_model", "tts-1").orEmpty()
        val speed = _state.value.speed

        try {
            val audio = TtsCloudClient.synthesize(
                endpoint = p.getString("xlate_endpoint", "https://openrouter.ai/api/v1").orEmpty(),
                apiKey = key,
                model = model,
                voice = voice,
                input = text,
                speed = speed
            )
            if (audio != null) {
                TtsEngine.playPcm(audio)
                if (_state.value.state == State.PLAYING) {
                    advanceAfterChunk()
                }
            } else {
                playAndroid(text)
            }
        } catch (e: Exception) {
            DebugLog.log("TTS", "cloud TTS failed", e)
            playAndroid(text)
        }
    }

    // --- helpers ----------------------------------------------------------------------------------

    private fun advanceAfterChunk() {
        val s = _state.value
        if (s.state != State.PLAYING) return
        val next = s.chunk + 1
        if (next >= s.chunkTotal) {
            _state.value = s.copy(state = State.DONE)
            return
        }
        val nextPara = chunks.getOrNull(next)?.paragraph ?: s.paragraph
        _state.value = s.copy(chunk = next, paragraph = nextPara)
        // Post to the scope to call playCurrent with the context we already have
        // (stored from the last start() call)
        val ctx = lastContext ?: return
        scope?.launch(Dispatchers.Default) {
            // "Speaking interval" (Moon+): a fixed pause between chunks.
            val interval = intervalFromPrefs()
            if (interval > 0) delay(interval)
            playCurrent(ctx)
        }
    }

    @Volatile private var lastContext: Context? = null
    fun setContext(context: Context) {
        lastContext = context.applicationContext
    }

    /** Persisted chars filters for the settings UI (list of f→t pairs). */
    fun currentFilters(context: Context): List<Pair<String, String>> {
        val p = context.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
        val json = p.getString("tts_char_filters", null) ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(o.optString("f") to o.optString("t"))
            }
        }
        return out
    }

    /** Save chars filters from the settings UI and recompile live. */
    fun saveFilters(context: Context, filters: List<Pair<String, String>>) {
        val arr = JSONArray()
        filters.forEach { (f, t) -> arr.put(JSONObject().put("f", f).put("t", t)) }
        context.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
            .edit().putString("tts_char_filters", arr.toString()).apply()
        if (prefs == null) prefs = context.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
        refreshFilters()
    }

    /** Clean shutdown — call from onCleared/onDestroy. */
    fun shutdown() {
        stop()
        TtsMedia.release()
        try { androidTts?.shutdown() } catch (_: Exception) {}
        androidTts = null
        ttsReady = false
    }
}
