package it.geiger.segnale

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/**
 * Generatore di clic stile contatore Geiger.
 * I clic sono casuali (processo di Poisson) con frequenza media [clicksPerSecond].
 * Quando [alarm] è attivo aggiunge un bip acuto intermittente ("molto vicino").
 */
class GeigerEngine {

    /** Clic medi al secondo. 0 = silenzio. Si può cambiare in qualsiasi momento. */
    @Volatile var clicksPerSecond: Double = 0.0

    /** true = nessun suono. Il motore gira lo stesso, così LED e ago restano vivi. */
    @Volatile var muted = false

    /** true = bip d'allarme sopra i clic. */
    @Volatile var alarm = false

    /** Numero di clic emessi finora: la UI lo legge per far lampeggiare il LED. */
    @Volatile var clickCount = 0L
        private set

    private val sampleRate = 44100
    private val maxWaitSamples = sampleRate / 10 // ricontrolla la frequenza ogni 100 ms
    @Volatile private var running = false
    private var thread: Thread? = null

    /** Suono di un singolo clic: breve scoppio di rumore che si smorza (~4 ms). */
    private val click: ShortArray = run {
        val n = sampleRate * 4 / 1000
        ShortArray(n) { i ->
            val envelope = exp(-i / (n / 5.0))
            ((Random.nextDouble() * 2 - 1) * envelope * 30000).toInt().toShort()
        }
    }

    fun start() {
        if (running) return
        running = true
        thread = Thread({ audioLoop() }, "geiger-audio").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun audioLoop() {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()

        val chunk = ShortArray(sampleRate / 100) // blocchi da 10 ms
        var untilEvent = 1L
        var eventIsClick = false
        var clickPos = -1

        // Bip d'allarme: 2,6 kHz, 80 ms acceso / 80 ms spento
        val beepPeriod = sampleRate * 160 / 1000
        val omega = 2.0 * PI * 2600.0 / sampleRate
        var beepT = 0L

        while (running) {
            for (i in chunk.indices) {
                var s = 0
                if (clickPos >= 0) {
                    s = click[clickPos].toInt()
                    if (++clickPos >= click.size) clickPos = -1
                }
                if (--untilEvent <= 0) {
                    if (eventIsClick) { clickPos = 0; clickCount++ }
                    // Prossimo evento: attesa esponenziale. Se è troppo lunga,
                    // ci fermiamo a 100 ms e ritiriamo a sorte (proprietà senza memoria).
                    val gap = exponentialGap(clicksPerSecond)
                    if (gap > maxWaitSamples) {
                        eventIsClick = false; untilEvent = maxWaitSamples.toLong()
                    } else {
                        eventIsClick = true; untilEvent = gap
                    }
                }
                if (alarm) {
                    if (beepT % beepPeriod < beepPeriod / 2) s += (sin(omega * beepT) * 9000).toInt()
                    beepT++
                } else {
                    beepT = 0
                }
                if (muted) s = 0
                chunk[i] = s.coerceIn(-32768, 32767).toShort()
            }
            track.write(chunk, 0, chunk.size)
        }
        track.stop()
        track.release()
    }

    /** Attesa (in campioni audio) fino al prossimo clic, distribuita esponenzialmente. */
    private fun exponentialGap(rate: Double): Long {
        if (rate <= 0.0) return Long.MAX_VALUE
        val seconds = -ln(1.0 - Random.nextDouble()) / rate
        return (seconds * sampleRate).toLong().coerceAtLeast(1)
    }
}
