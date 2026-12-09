package it.geiger.segnale

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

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
 * Per ogni fonte teniamo l'RSSI medio in 36 spicchi di bussola da 10°.
 */
class BearingTracker(private val bins: Int = 36, private val maxAgeMs: Long = 20_000) {
    private val level = DoubleArray(bins) { Double.NaN }
    private val time = LongArray(bins)

    fun add(headingDeg: Float, rssi: Double, now: Long) {
        val b = (((headingDeg / 360f) * bins).toInt() % bins + bins) % bins
        val stale = level[b].isNaN() || now - time[b] > maxAgeMs
        level[b] = if (stale) rssi else level[b] + 0.4 * (rssi - level[b])
        time[b] = now
    }

    /** Direzione in gradi rispetto al Nord, oppure null se non hai ancora girato abbastanza. */
    fun bearing(now: Long): Float? {
        var covered = 0
        for (b in 0 until bins) if (fresh(b, now)) covered++
        if (covered < bins * 2 / 3) return null // serve almeno un giro di ~240°

        var bestScore = Double.NEGATIVE_INFINITY
        var bestBin = -1
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (b in 0 until bins) {
            // media pesata sugli spicchi vicini: un singolo picco casuale non basta
            var sum = 0.0
            var w = 0.0
            for (k in -2..2) {
                val j = (b + k + bins) % bins
                if (fresh(j, now)) { val wk = 3.0 - abs(k); sum += wk * level[j]; w += wk }
            }
            if (w == 0.0) continue
            val s = sum / w
            if (s > bestScore) { bestScore = s; bestBin = b }
            lo = min(lo, s); hi = max(hi, s)
        }
        // senza almeno 4 dB di differenza tra davanti e dietro la direzione non è affidabile
        if (bestBin < 0 || hi - lo < 4.0) return null
        return (bestBin + 0.5f) * 360f / bins
    }

    /** DIAGNOSI: spicchi coperti e differenza max-min tra gli spicchi (dB). */
    fun debug(now: Long): String {
        var n = 0
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (b in 0 until bins) if (fresh(b, now)) { n++; lo = min(lo, level[b]); hi = max(hi, level[b]) }
        return if (n == 0) "cov=0/$bins" else "cov=$n/$bins spread=%.1f".format(hi - lo)
    }

    private fun fresh(b: Int, now: Long) = !level[b].isNaN() && now - time[b] <= maxAgeMs
}
