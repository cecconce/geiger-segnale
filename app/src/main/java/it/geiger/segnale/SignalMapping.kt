package it.geiger.segnale

import kotlin.math.pow

/**
 * Converte la potenza del segnale (RSSI, in dBm) in clic al secondo.
 *
 * Curva esponenziale: ogni 10 dB in più il ritmo raddoppia (×2,1). L'orecchio sente i rapporti,
 * non le differenze, quindi l'accelerazione si avverte a ogni distanza.
 *   10 m ≈ 2 clic/s · 5 m ≈ 3 · 2 m ≈ 6 · 1 m ≈ 10 · 50 cm ≈ 17 · attaccato = 45
 *
 * @param rssiAt1m segnale tipico a 1 m: il WiFi trasmette più forte del Bluetooth.
 */
fun rssiToClicksPerSecond(rssi: Double, rssiAt1m: Double): Double {
    val t = ((rssi - (rssiAt1m - 40)) / 60).coerceIn(0.0, 1.0) // 0 = appena percepibile, 1 = attaccato
    return 0.5 * 90.0.pow(t)
}

/**
 * Allarme "molto vicino" con isteresi: si accende sotto 0,8 m e si spegne solo sopra 1,3 m.
 * Con una soglia sola, l'RSSI che balla di ±5 dB farebbe suonare e tacere l'allarme di continuo.
 */
fun updateVeryClose(wasClose: Boolean, meters: Double): Boolean =
    if (wasClose) meters < 1.3 else meters < 0.8

/**
 * Ogni quanti millisecondi vibrare, null = lontano, non vibrare.
 * Oltre 4 m niente; da lì in poi i colpetti si infittiscono, da uno ogni 1,5 s a uno ogni 0,5 s.
 */
fun vibrationPeriodMs(meters: Double, veryClose: Boolean): Long? = when {
    veryClose -> 500L
    meters > 4.0 -> null
    else -> (500 + 1000 * (meters - 0.8).coerceAtLeast(0.0) / 3.2).toLong()
}

/**
 * Quanto è "sospetta" una fonte durante una verifica: 0 = ignorala, 100 = vai a vedere subito.
 * Decide il colore della striscia nell'elenco (verde < 30 ≤ ambra < 60 ≤ rosso).
 *
 * TODO (tocca a te!): questa è una versione base. Sei tu che conosci l'aula: decidi i pesi.
 * Domande da farti:
 *  - Un paio di AirPods con la custodia aperta è sospetto quanto un telefono?
 *  - Uno smartwatch al polso (Usage.ON_WRIST) va trattato come un telefono?
 *  - La distanza deve contare? (es. +10 se è a meno di 1 m da un banco)
 *  - "SCHERMO ACCESO" e "IN CHIAMATA" valgono uguale?
 */
fun suspicionScore(kind: Kind, activity: Usage, meters: Double, inBaseline: Boolean): Int {
    if (inBaseline) return 0
    var s = when (kind) {
        Kind.PHONE -> 50
        Kind.WATCH -> 45
        Kind.EARBUDS -> 40
        Kind.COMPUTER -> 20
        Kind.TRACKER, Kind.OTHER -> 10
        Kind.BEACON, Kind.WIFI -> 0
    }
    if (activity.inUse) s += 45
    return s.coerceIn(0, 100)
}
