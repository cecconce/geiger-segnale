package it.geiger.segnale

/**
 * Converte la potenza del segnale (RSSI, in dBm) in clic al secondo.
 *
 * RSSI tipici:  -30 dBm = attaccato alla fonte
 *               -60 dBm = stessa stanza
 *               -90 dBm = lontano / dietro muri
 *
 * TODO (tocca a te!): questa è una versione base, lineare in dBm.
 * Prova a migliorarla — vedi le note nella chat. Idee:
 *  - una curva esponenziale, così negli ultimi metri il ritmo "esplode"
 *  - una soglia sotto cui c'è silenzio totale
 *  - cambiare MIN/MAX in base al tuo telefono
 */
fun rssiToClicksPerSecond(rssi: Double): Double {
    val far = -95.0   // dBm considerati "lontanissimo"
    val near = -35.0  // dBm considerati "ci sei sopra"
    val t = ((rssi - far) / (near - far)).coerceIn(0.0, 1.0) // 0..1
    return 0.5 + t * 39.5 // da 0,5 a 40 clic/s
}

/**
 * Allarme "molto vicino" con isteresi: si accende sotto 0,8 m e si spegne solo sopra 1,3 m.
 * Con una soglia sola, l'RSSI che balla di ±5 dB farebbe suonare e tacere l'allarme di continuo.
 */
fun updateVeryClose(wasClose: Boolean, meters: Double): Boolean =
    if (wasClose) meters < 1.3 else meters < 0.8

/**
 * Quanto è "sospetta" una fonte durante una verifica: 0 = ignorala, 100 = vai a vedere subito.
 * Decide il colore sul radar (verde < 30 ≤ ambra < 60 ≤ rosso), l'ordine della lista,
 * il filtro "Solo sospetti" e quali fonti segue il Geiger in AUTO (≥ 40).
 *
 * TODO (tocca a te!): questa è una versione base. Sei tu che conosci l'aula: decidi i pesi.
 * Domande da farti:
 *  - Un paio di AirPods con la custodia aperta è sospetto quanto un telefono?
 *  - Uno smartwatch al polso (Activity.ON_WRIST) va trattato come un telefono?
 *  - La distanza deve contare? (es. +10 se è a meno di 1 m da un banco)
 *  - "SCHERMO ACCESO" e "IN CHIAMATA" valgono uguale?
 */
fun suspicionScore(kind: Kind, activity: Activity, meters: Double, inBaseline: Boolean): Int {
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
