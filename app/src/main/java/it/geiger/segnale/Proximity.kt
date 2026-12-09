package it.geiger.segnale

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Filtro di Kalman 1D sull'RSSI.
 * Con q=1.5 e r=9 il guadagno a regime è ~0,33: liscia come la vecchia media mobile,
 * ma si adatta da solo quando arrivano pochi pacchetti (all'inizio si fida di più delle misure).
 */
class RssiKalman(private val q: Double = 1.5, private val r: Double = 9.0) {
    private var x = Double.NaN
    private var p = r

    fun update(z: Double): Double {
        if (x.isNaN()) { x = z; p = r; return x }
        p += q
        val k = p / (p + r)
        x += k * (z - x)
        p *= (1 - k)
        return x
    }
}

/**
 * Distanza stimata con il modello log-distanza: RSSI = RSSI(1 m) − 10·n·log10(d).
 * n ≈ 2 all'aperto, 2–3 in un'aula piena di persone (i corpi assorbono i 2,4 GHz).
 * È una stima grezza: ±50% è normale, per questo sul radar la scala è logaritmica.
 */
fun rssiToMeters(rssi: Double, rssiAt1m: Double, n: Double = 2.2): Double =
    10.0.pow((rssiAt1m - rssi) / (10.0 * n)).coerceIn(0.1, 30.0)

/**
 * Stima la direzione di una fonte con la "schermatura del corpo":
 * tenendo il telefono davanti al petto e girando su se stessi, il corpo blocca
 * il segnale che arriva da dietro, quindi l'RSSI è massimo quando si guarda verso la fonte.
 *
 * Perché non a "spicchi": sul telefono vero arrivano solo 1–3 pacchetti al secondo per fonte,
 * quindi in un giro di 10–15 s si hanno 10–40 letture sparse. Invece di riempire 36 spicchi,
 * adattiamo a tutte le letture la curva  RSSI(θ) ≈ a + c·cos θ + s·sin θ  (minimi quadrati):
 * il massimo della curva è la direzione, e bastano ~6 letture distribuite sul giro.
 * Si usano gli RSSI grezzi: quelli filtrati arrivano in ritardo e sposterebbero la direzione
 * nel verso in cui stai girando.
 */
class BearingEstimator(
    private val windowMs: Long = 25_000,
    private val maxSamples: Int = 300,
    /** Per quanto tenere l'ultima direzione dopo il giro (mentre cammini verso la fonte). */
    private val holdMs: Long = 60_000,
) {

    /**
     * @param confident true = differenza davanti/dietro netta (freccia piena);
     *                  false = solo "direzione probabile" (freccia vuota + spicchio di incertezza).
     * @param uncertaintyDeg mezza larghezza dello spicchio, in gradi.
     * @param held true = non è di adesso, è quella dell'ultimo giro (le sue letture sono scadute).
     */
    data class Estimate(
        val bearingDeg: Float, val contrastDb: Double, val confident: Boolean, val uncertaintyDeg: Float,
        val held: Boolean = false,
    )

    private var last: Estimate? = null
    private var lastAt = 0L

    /** Risultato grezzo dell'adattamento, anche quando non basta per una direzione (diagnosi). */
    class Fit(val n: Int, val gapDeg: Float, val ampDb: Double, val sigmaDb: Double, val bearingDeg: Float) {
        /** Ampiezza minima perché la differenza davanti/dietro sia netta rispetto al "ballo" dell'RSSI. */
        val neededAmpDb get() = max(1.5, 1.5 * sigmaDb * sqrt(2.0 / n))
    }

    private val head = ArrayDeque<Float>()
    private val level = ArrayDeque<Double>()
    private val time = ArrayDeque<Long>()

    fun add(headingDeg: Float, rssi: Double, now: Long) {
        head.addLast(((headingDeg % 360f) + 360f) % 360f)
        level.addLast(rssi)
        time.addLast(now)
        while (time.size > maxSamples) drop()
    }

    /** Direzione rispetto al Nord, oppure null se il giro non basta o il segnale è piatto. */
    fun estimate(now: Long): Estimate? {
        val fresh = freshEstimate(now)
        if (fresh != null) { last = fresh; lastAt = now; return fresh }
        val l = last ?: return null
        return if (now - lastAt <= holdMs) l.copy(held = true) else null
    }

    private fun freshEstimate(now: Long): Estimate? {
        val f = fit(now) ?: return null
        if (f.n < 6) return null
        if (f.gapDeg > 160f) return null // serve aver guardato in almeno ~200° di giro
        // Sotto questa soglia la "direzione" sarebbe solo rumore: meglio non disegnare niente
        val weakNeed = max(0.75, f.sigmaDb * sqrt(2.0 / f.n))
        if (f.ampDb < weakNeed) return null
        // Incertezza angolare ≈ (errore sull'ampiezza) / ampiezza, in radianti
        val unc = Math.toDegrees(f.sigmaDb * sqrt(2.0 / f.n) / f.ampDb).coerceIn(8.0, 60.0).toFloat()
        return Estimate(f.bearingDeg, 2 * f.ampDb, f.ampDb >= f.neededAmpDb, unc)
    }

    /** Adatta RSSI(θ) ≈ a + c·cos θ + s·sin θ alle letture recenti; null se sono troppo poche. */
    fun fit(now: Long): Fit? {
        prune(now)
        val n = time.size
        if (n < 3) return null
        val gap = largestGapDeg()
        // Con le letture tutte nella stessa direzione il sistema è quasi singolare e l'ampiezza
        // "esplode" (visto sul telefono: 150914 dB). Lì non c'è niente da stimare.
        if (gap > 200f) return Fit(n, gap, 0.0, 0.0, 0f)

        // Equazioni normali dei minimi quadrati per (a, c, s)
        val m = Array(3) { DoubleArray(3) }
        val v = DoubleArray(3)
        for (i in 0 until n) {
            val t = Math.toRadians(head[i].toDouble())
            val row = doubleArrayOf(1.0, cos(t), sin(t))
            for (r in 0..2) {
                v[r] += row[r] * level[i]
                for (k in 0..2) m[r][k] += row[r] * row[k]
            }
        }
        val (a, c, s) = solve3(m, v) ?: return null
        val amp = hypot(c, s)
        var rss = 0.0
        for (i in 0 until n) {
            val t = Math.toRadians(head[i].toDouble())
            val r = level[i] - (a + c * cos(t) + s * sin(t))
            rss += r * r
        }
        val sigma = sqrt(rss / max(1, n - 3))
        val deg = ((Math.toDegrees(atan2(s, c)) + 360.0) % 360.0).toFloat()
        return Fit(n, gap, amp, sigma, deg)
    }

    /** Quali dei [sectors] settori di bussola hai già "guardato" (per disegnare il giro sul radar). */
    fun coveredSectors(now: Long, sectors: Int = 12): BooleanArray {
        prune(now)
        val out = BooleanArray(sectors)
        for (h in head) out[((h / 360f * sectors).toInt()).coerceIn(0, sectors - 1)] = true
        return out
    }

    /** DIAGNOSI */
    fun debug(now: Long): String {
        val f = fit(now) ?: return "n=${time.size} (poche letture)"
        return "n=%d gap=%.0f cov=%d/12 amp=%.2f serve=%.2f sigma=%.2f fitDir=%.0f ok=%s".format(
            f.n, f.gapDeg, coveredSectors(now).count { it }, f.ampDb, f.neededAmpDb, f.sigmaDb,
            f.bearingDeg, estimate(now) != null,
        )
    }

    /** Il buco più grande (in gradi) tra le direzioni in cui hai letto il segnale. */
    private fun largestGapDeg(): Float {
        val sorted = head.sorted()
        var gap = sorted.first() + 360f - sorted.last()
        for (i in 1 until sorted.size) gap = max(gap, sorted[i] - sorted[i - 1])
        return gap
    }

    private fun prune(now: Long) {
        while (time.isNotEmpty() && now - time.first() > windowMs) drop()
    }

    private fun drop() { head.removeFirst(); level.removeFirst(); time.removeFirst() }
}

/** Risolve un sistema 3×3 (eliminazione di Gauss con pivot); null se è singolare. */
private fun solve3(m: Array<DoubleArray>, v: DoubleArray): DoubleArray? {
    val a = Array(3) { r -> doubleArrayOf(m[r][0], m[r][1], m[r][2], v[r]) }
    for (col in 0..2) {
        val p = (col..2).maxByOrNull { abs(a[it][col]) }!!
        if (abs(a[p][col]) < 1e-9) return null
        val tmp = a[col]; a[col] = a[p]; a[p] = tmp
        for (r in 0..2) if (r != col) {
            val f = a[r][col] / a[col][col]
            for (k in col..3) a[r][k] -= f * a[col][k]
        }
    }
    return DoubleArray(3) { a[it][3] / a[it][it] }
}

/**
 * Direzione verso cui "guardi" (gradi dal Nord), dalla matrice di rotazione del sensore.
 * Somma la direzione del bordo alto (asse Y) e quella del retro (asse −Z) proiettate in orizzontale:
 * col telefono piatto conta il bordo alto, col telefono in piedi davanti a te conta il retro,
 * e a metà strada puntano tutte e due in avanti. Così non c'è il blocco cardanico che
 * SensorManager.getOrientation ha quando il telefono è verticale.
 */
fun headingFromRotation(r: FloatArray): Float {
    val x = r[1] - r[2] // componente Est
    val y = r[4] - r[5] // componente Nord
    return ((Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat() + 360f) % 360f)
}
