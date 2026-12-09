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

/** 0..100 per la barra sullo schermo. */
fun rssiToPercent(rssi: Double): Int =
    (((rssi + 100.0) / 70.0) * 100).toInt().coerceIn(0, 100)
