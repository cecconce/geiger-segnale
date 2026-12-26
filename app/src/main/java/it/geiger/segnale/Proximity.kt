package it.geiger.segnale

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
 * Nel Bluetooth 127 non è un segnale: vuol dire "misura non disponibile". Preso per buono farebbe
 * sembrare il dispositivo attaccato al telefono e manderebbe la freccia dove è capitato.
 */
fun isRealRssi(rssi: Int) = rssi in -126..20
