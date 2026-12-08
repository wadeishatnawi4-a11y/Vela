package app.vela.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Recorded Arabic guidance: every fixed piece of [app.vela.core.i18n.ArNavStrings] (turns,
 * distances, numbers, fixed lines) is a clip in `assets/voice_ar`, made at build time by
 * `tools/hongqi/make_voice_ar.py`. A line is spoken by joining its clips, offline. A place name
 * after a preposition is skipped with the preposition. A line with any other text the clips do not
 * cover is not handled here and goes to the normal voice.
 *
 * Clips are 16 kHz mono 16-bit little-endian PCM, silence trimmed.
 */
class ClipVoice private constructor(private val context: Context, private val index: Map<String, String>, private val dir: String) {

    private val maxKeyTokens = index.keys.maxOf { it.count { c -> c == ' ' } + 1 }
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "VelaClips").apply { isDaemon = true } }
    private val generation = AtomicInteger(0)
    @Volatile private var track: AudioTrack? = null
    @Volatile var volume: Float = 1f

    /** Speak [text] from clips. False when the clips do not cover it (nothing played). */
    fun speak(text: String, interrupt: Boolean, onDone: () -> Unit): Boolean {
        val files = plan(text) ?: return false
        val gen = if (interrupt) { stopNow(); generation.get() } else generation.get()
        exec.execute {
            try {
                if (gen == generation.get()) play(files, gen)
            } catch (_: Throwable) {
            } finally {
                onDone()
            }
        }
        return true
    }

    /** The clip files for [text] in order ("" = a short pause, "." = a long one), or null when the
     *  clips do not cover it. */
    fun plan(text: String): List<String>? {
        val toks = tokenize(text)
        if (toks.isEmpty()) return null
        val out = ArrayList<String>()
        val keys = ArrayList<String?>()
        var i = 0
        var spoke = false
        while (i < toks.size) {
            val t = toks[i]
            if (t in PUNCT) {
                if (out.isNotEmpty() && out.last() != "" && out.last() != ".") {
                    out += if (t == "." || t == "؛") "." else ""; keys += null
                }
                i++; continue
            }
            var matched = 0
            var file: String? = null
            var key: String? = null
            var n = minOf(maxKeyTokens, toks.size - i)
            while (n > 0) {
                val part = toks.subList(i, i + n)
                if (part.none { it in PUNCT }) {
                    val k = part.joinToString(" ")
                    file = index[k]
                    if (file != null) { matched = n; key = k; break }
                }
                n--
            }
            if (file != null) {
                out += file; keys += key; spoke = true; i += matched; continue
            }
            // A number with no clip of its own ("12.3"): its whole part, then فاصلة and each digit.
            number(t)?.let { parts ->
                parts.forEach { out += it; keys += null }
                spoke = true; i++
                continue
            }
            val prev = keys.lastOrNull()
            if (prev == null || prev !in PREPOSITIONS) return null
            out.removeAt(out.size - 1); keys.removeAt(keys.size - 1)
            while (i < toks.size && toks[i] !in PUNCT) i++
        }
        if (!spoke) return null
        while (out.isNotEmpty() && (out.last() == "" || out.last() == ".")) { out.removeAt(out.size - 1); keys.removeAt(keys.size - 1) }
        return out.takeIf { o -> o.any { it != "" && it != "." } }
    }

    private fun number(t: String): List<String>? {
        val m = NUMBER.matchEntire(t) ?: return null
        val whole = index[m.groupValues[1]] ?: return null
        val frac = m.groupValues[2]
        if (frac.isEmpty()) return listOf(whole)
        val point = index["فاصلة"] ?: return null
        val digits = frac.map { d -> index[if (d == '0') "صفر" else d.toString()] ?: return null }
        return listOf(whole, point) + digits
    }

    private fun play(files: List<String>, gen: Int) {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setBufferSizeInBytes(maxOf(min, RATE / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        try {
            t.setVolume(volume.coerceIn(0f, 1f))
            t.play()
            var written = 0
            fun silence(ms: Int) {
                val b = ByteArray(RATE / 1000 * ms * 2)
                t.write(b, 0, b.size); written += b.size
            }
            silence(40)
            files.forEachIndexed { n, f ->
                if (gen != generation.get()) return
                when (f) {
                    "" -> silence(170)
                    "." -> silence(330)
                    else -> {
                        val pcm = context.assets.open("$dir/$f").use { it.readBytes() }
                        t.write(pcm, 0, pcm.size); written += pcm.size
                        if (n + 1 < files.size && files[n + 1] != "" && files[n + 1] != ".") silence(45)
                    }
                }
            }
            silence(120)
            // Wait for the queued audio to play out before reporting done.
            val frames = written / 2
            val deadline = System.currentTimeMillis() + frames * 1000L / RATE + 1500
            while (gen == generation.get() && t.playbackHeadPosition < frames - RATE / 20 &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(20)
        } finally {
            runCatching { t.stop() }
            runCatching { t.release() }
            if (track === t) track = null
        }
    }

    private fun stopNow() {
        generation.incrementAndGet()
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    fun stop() = stopNow()

    companion object {
        const val DIR = "voice_ar"
        private const val RATE = 16_000
        private val PUNCT = setOf("،", ",", ".", "؛", ":", "!", "?", "؟")
        /** Words that bring in a name. A name after one is skipped with it. */
        private val PREPOSITIONS = setOf("إلى", "على", "في", "نحو", "باتجاه", "رقم")

        /** Words and punctuation, the same split as the clip maker's. */
        fun tokenize(text: String): List<String> {
            val out = ArrayList<String>()
            for (raw in text.trim().split(Regex("\\s+"))) {
                if (raw.isEmpty()) continue
                var w = raw
                val tail = ArrayList<String>()
                while (w.isNotEmpty() && w.substring(0, 1) in PUNCT) { out += w.substring(0, 1); w = w.substring(1) }
                while (w.isNotEmpty() && w.substring(w.length - 1) in PUNCT) { tail.add(0, w.substring(w.length - 1)); w = w.substring(0, w.length - 1) }
                if (w.isNotEmpty()) out += w
                out += tail
            }
            return out
        }

        private val NUMBER = Regex("""(\d+)(?:\.(\d+))?""")

        /** The recorded voices the app can carry, by key: assets/voice_ar_<key>, or assets/voice_ar. */
        val PACKS = listOf("alice", "daniel", "sana")
        private val loaded = HashMap<String, ClipVoice?>()

        /** The clip voice picked in Settings (`voice_clips_pack`), else the first one the app carries;
         *  null when it carries none. */
        fun get(context: Context): ClipVoice? {
            val want = context.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
                .getString("voice_clips_pack", null)
            val order = listOfNotNull(want) + PACKS + listOf("")
            for (key in order) {
                val v = load(context, key)
                if (v != null) return v
            }
            return null
        }

        /** Stops whichever recorded voice is speaking. */
        fun stopAll() = synchronized(loaded) { loaded.values.forEach { it?.stop() } }

        /** Whether the app carries the recorded voice [key]. */
        fun has(context: Context, key: String): Boolean = load(context, key) != null

        private fun load(context: Context, key: String): ClipVoice? = synchronized(loaded) {
            loaded.getOrPut(key) {
                val dir = if (key.isEmpty()) DIR else "${DIR}_$key"
                runCatching {
                    val idx = HashMap<String, String>()
                    context.assets.open("$dir/index.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { l ->
                            val tab = l.indexOf('\t')
                            if (tab > 0) idx[tokenize(l.substring(tab + 1)).joinToString(" ")] = l.substring(0, tab)
                        }
                    }
                    if (idx.isEmpty()) null else ClipVoice(context.applicationContext, idx, dir)
                }.getOrNull()
            }
        }
    }
}
