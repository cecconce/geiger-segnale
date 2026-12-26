package it.geiger.segnale

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.nothing.ketchum.Common
import com.nothing.ketchum.Glyph
import com.nothing.ketchum.GlyphMatrixManager
import kotlin.math.hypot

/**
 * Le luci sul retro dei Nothing con la Glyph Matrix: Phone (3) e Phone (4a) Pro.
 * Sugli altri telefoni non fa niente: il kit Nothing non viene nemmeno toccato.
 */
class GlyphLight(private val context: Context) {
    private var manager: GlyphMatrixManager? = null
    private var ready = false
    private var shown: Boolean? = null // null = spente, altrimenti quale dei due disegni si vede
    private var full = IntArray(0)
    private var ring = IntArray(0)

    /** Si collega al servizio delle luci, senza accendere niente. */
    fun connect() {
        if (manager != null || Build.VERSION.SDK_INT < 33 || !Build.MANUFACTURER.equals("Nothing", true)) return
        attempt("collegamento") {
            val device = when {
                Common.is23112() -> Glyph.DEVICE_23112
                Common.is25111p() -> Glyph.DEVICE_25111p
                else -> return
            }
            val size = Common.getDeviceMatrixLength()
            full = glyphDisc(size, 0.0)
            ring = glyphDisc(size, 0.6)
            val m = GlyphMatrixManager.getInstance(context.applicationContext)
            manager = m
            m.init(object : GlyphMatrixManager.Callback {
                override fun onServiceConnected(name: ComponentName?) {
                    attempt("registrazione") { ready = m.register(device) }
                    Log.i(TAG, "Glyph $device ($size×$size) pronto: $ready")
                }
                override fun onServiceDisconnected(name: ComponentName?) { ready = false; shown = null }
            })
        }
    }

    /** Lampeggio: disco pieno quando [beat] è vero, anello quando è falso. */
    fun flash(beat: Boolean) {
        if (!ready || shown == beat) return
        attempt("accensione") { manager?.setAppMatrixFrame(if (beat) full else ring); shown = beat }
    }

    fun off() {
        if (shown == null) return
        shown = null
        attempt("spegnimento") { manager?.closeAppMatrix() }
    }

    fun disconnect() {
        off()
        attempt("scollegamento") { manager?.unInit() }
        manager = null; ready = false
    }

    /** Le luci sono un di più: se il servizio Nothing dà errore, la ricerca deve continuare lo stesso. */
    private inline fun attempt(what: String, action: () -> Unit) {
        try { action() } catch (e: Exception) { Log.w(TAG, "Glyph: $what non riuscito", e) }
        catch (e: LinkageError) { Log.w(TAG, "Glyph: kit non compatibile", e) }
    }

    private companion object { const val TAG = "GeigerGlyph" }
}

/** Disegno [size]×[size] per la matrice: luci accese tra [inner] e 1 volte il raggio, il resto spento. */
fun glyphDisc(size: Int, inner: Double): IntArray {
    val c = (size - 1) / 2.0
    return IntArray(size * size) {
        val r = hypot(it % size - c, it / size - c) / (size / 2.0)
        if (r in inner..1.0) 255 else 0
    }
}
