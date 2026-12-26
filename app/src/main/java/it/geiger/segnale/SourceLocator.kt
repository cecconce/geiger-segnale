package it.geiger.segnale

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Quanto fidarsi della freccia, visti i passi fatti. Con pochi passi basta uno all'indietro o di
 * lato (il contapassi li crede in avanti) per girare la freccia dalla parte opposta: nelle prove
 * vere è successo a 9 passi, con sicurezza 0,87. In simulazione la freccia verde è giusta
 * nell'86-90% dei casi sotto i 15 passi e nel 97-99% dopo.
 */
fun trustedConfidence(confidence: Double, steps: Int): Double = when {
    steps < 10 -> min(confidence, 0.5)  // "forse"
    steps < 15 -> min(confidence, 0.75) // al massimo "probabile"
    else -> confidence
}

/**
 * Trova da che parte è una fonte radio MENTRE CAMMINI.
 *
 * Un'antenna sola misura quanto è forte il segnale, non da dove arriva. Ma se so dove mi sono
 * spostato (contapassi + giroscopio) ho tante misure prese in punti diversi, e posso chiedermi:
 * "in quale punto dovrebbe stare la fonte per spiegare tutte queste misure?".
 *
 * Provo 504 punti attorno a te (36 direzioni × 14 distanze). Per ognuno calcolo i segnali che
 * avrei dovuto ricevere e li confronto con quelli ricevuti:
 *   RSSI atteso = potenza a 1 m − 10·n·log10(distanza) − schermatura del corpo se è alle spalle.
 * La freccia è la media delle direzioni, pesate con la probabilità di ogni punto. Se i punti
 * probabili sono tutti da una parte la lunghezza della media è vicina a 1 (freccia sicura),
 * se sono sparsi intorno è vicina a 0 (non lo so ancora).
 *
 * Coordinate in metri dal punto di partenza; angoli in radianti, 0 = asse y, senso orario.
 */
class SourceLocator(
    private val pathLossN: Double = 2.3,
    private val bodyShadowDb: Double = 6.0,
    private val powerSigmaDb: Double = 8.0,
    /** Errore "di posto": riflessi su muri e banchi. Non cala aspettando fermi, solo spostandosi. */
    private val fadingDb: Double = 5.5,
    /** Errore della singola lettura: questo invece si media. */
    private val noiseDb: Double = 4.0,
    /** Le misure vecchie pesano la metà ogni minuto: l'errore del contapassi si accumula. */
    private val halfLifeMs: Double = 60_000.0,
    private val cellM: Double = 0.6,
) {
    /** @param confidence 0..1: sopra 0,8 la direzione è giusta (entro 45°) nel 98% dei casi simulati. */
    class Estimate(val bearingRad: Double, val confidence: Double)

    /** Letture prese nello stesso posto (60 cm) e guardando dalla stessa parte (45°): contano come una. */
    private class Pose(var x: Double, var y: Double, var s: Double, var c: Double, var rssi: Double, var time: Long) {
        var n = 1
    }

    private val poses = HashMap<Long, Pose>()
    val poseCount get() = poses.size

    fun reset() = poses.clear()

    fun add(x: Double, y: Double, headingRad: Double, rssi: Double, now: Long) {
        val turn = 2 * PI
        val h = ((headingRad % turn) + turn) % turn
        val sector = min(7, floor(h / (turn / 8)).toInt())
        val ix = floor(x / cellM).toLong() + 50_000
        val iy = floor(y / cellM).toLong() + 50_000
        val key = (ix * 100_000 + iy) * 8 + sector
        val p = poses[key]
        if (p == null) {
            poses[key] = Pose(x, y, sin(h), cos(h), rssi, now)
            if (poses.size > MAX_POSES) poses.entries.minByOrNull { it.value.time }?.let { poses.remove(it.key) }
            return
        }
        p.n = min(p.n + 1, 12)
        val a = 1.0 / p.n
        p.x += a * (x - p.x); p.y += a * (y - p.y)
        p.s += a * (sin(h) - p.s); p.c += a * (cos(h) - p.c)
        p.rssi += a * (rssi - p.rssi)
        p.time = now
    }

    /** Direzione della fonte vista da (x, y); null finché le misure vengono tutte dallo stesso posto. */
    fun estimate(x: Double, y: Double, rssiAt1m: Double, now: Long): Estimate? {
        poses.values.removeAll { now - it.time > 3 * halfLifeMs }
        val list = poses.values.toList()
        if (list.size < 2) return null
        var count = 0.0 // quante misure ho, contando mezza quella di un minuto fa
        val w = DoubleArray(list.size) {
            val age = 0.5.pow((now - list[it].time) / halfLifeMs)
            count += age
            age / (fadingDb * fadingDb + noiseDb * noiseDb / list[it].n)
        }
        val wSum = w.sum()
        val prior = 1.0 / (powerSigmaDb * powerSigmaDb)
        val cost = DoubleArray(CELLS)
        var best = Double.MAX_VALUE
        for (cell in 0 until CELLS) {
            val sx = x + RADII[cell / DIRS] * SIN[cell % DIRS]
            val sy = y + RADII[cell / DIRS] * COS[cell % DIRS]
            var s1 = 0.0
            var s2 = 0.0
            for (i in list.indices) {
                val p = list[i]
                val dx = sx - p.x
                val dy = sy - p.y
                val d = sqrt(dx * dx + dy * dy) + 1e-6 // hypot è molto più lenta, qui gira 100 mila volte
                val facing = (dx * p.s + dy * p.c) / d // 1 = davanti a me, −1 = alle spalle
                val expected = -10 * pathLossN * log10(max(d, 0.4)) - bodyShadowDb * (1 - facing) / 2
                val r = p.rssi - expected
                s1 += w[i] * r
                s2 += w[i] * r * r
            }
            // La potenza a 1 m non si conosce bene: per ogni punto uso quella che lo spiega meglio,
            // ma senza allontanarmi troppo dal valore tipico.
            val a = (rssiAt1m * prior + s1) / (prior + wSum)
            cost[cell] = s2 - 2 * a * s1 + a * a * wSum + (a - rssiAt1m) * (a - rssiAt1m) * prior
            if (cost[cell] < best) best = cost[cell]
        }
        // Il punto migliore non è per forza buono: se nemmeno lui spiega le letture (riflessi, passi
        // contati male), allargo l'incertezza in proporzione, invece di dirmi sicuro di una direzione.
        val doubt = max(1.0, best / max(1.0, count - 2))
        var total = 0.0
        var vx = 0.0
        var vy = 0.0
        for (cell in 0 until CELLS) {
            val p = exp(-0.5 * (cost[cell] - best) / doubt)
            total += p
            vx += p * SIN[cell % DIRS]
            vy += p * COS[cell % DIRS]
        }
        return Estimate(atan2(vx, vy), hypot(vx, vy) / total)
    }

    private companion object {
        const val DIRS = 36
        const val RINGS = 14
        const val CELLS = DIRS * RINGS
        const val MAX_POSES = 200
        /** Da 0,5 a 20 m, sempre più larghi: vicino serve precisione, lontano no. */
        val RADII = DoubleArray(RINGS) { 0.5 * exp(ln(40.0) * it / (RINGS - 1)) }
        val SIN = DoubleArray(DIRS) { sin(2 * PI * it / DIRS) }
        val COS = DoubleArray(DIRS) { cos(2 * PI * it / DIRS) }
    }
}
