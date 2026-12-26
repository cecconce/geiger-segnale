package it.geiger.segnale

/**
 * Quando riavviare la scansione Bluetooth. Android declassa le scansioni che durano troppo: non dà
 * errori, semplicemente smette di consegnare letture. Il limite lo decide il telefono (30 minuti
 * nei vecchi Android, 5 minuti misurati su un Nothing), quindi mi difendo in due modi:
 * riavvio comunque ogni 3 minuti, e anche prima se non arriva niente da nessuno per 15 secondi.
 *
 * Non più spesso di così: dopo 5 avvii in 30 secondi Android blocca le scansioni.
 */
fun bleScanNeedsRestart(now: Long, startedAt: Long, lastResultAt: Long): Boolean =
    now - startedAt > 3 * 60_000 || now - maxOf(startedAt, lastResultAt) > 15_000
