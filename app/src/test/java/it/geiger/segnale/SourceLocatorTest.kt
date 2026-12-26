package it.geiger.segnale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

class SourceLocatorTest {

    /** Cammina lungo i tratti [legs] (est, nord) e ritorna (errore in gradi, sicurezza). */
    private fun walk(seed: Long, srcX: Double, srcY: Double, vararg legs: Pair<Double, Double>): Pair<Double, Double> {
        val rnd = Random(seed)
        val loc = SourceLocator()
        var x = 0.0
        var y = 0.0
        var t = 0L
        for ((dx, dy) in legs) {
            val len = hypot(dx, dy)
            val h = atan2(dx, dy)
            repeat((len / 0.35).toInt()) {
                x += dx / len * 0.35; y += dy / len * 0.35; t += 450
                val vx = srcX - x
                val vy = srcY - y
                val d = max(hypot(vx, vy), 0.2)
                val facing = (vx * sin(h) + vy * cos(h)) / d
                loc.add(x, y, h, -62 - 22 * log10(d) - 5 * (1 - facing) / 2 + rnd.nextGaussian() * 4, t)
            }
        }
        val e = loc.estimate(x, y, -60.0, t)!!
        return Math.toDegrees(angle(e.bearingRad - atan2(srcX - x, srcY - y))) to e.confidence
    }

    private fun angle(a: Double) = abs(atan2(sin(a), cos(a)))

    @Test
    fun `andando dritti verso la fonte la freccia punta avanti`() {
        val ok = (1L..40L).count { walk(it, 0.5, 10.0, 0.0 to 6.0).first < 40 }
        assertTrue("$ok su 40", ok >= 37)
    }

    @Test
    fun `se la fonte è alle spalle la freccia punta indietro`() {
        val ok = (1L..40L).count { walk(it, 0.5, -2.0, 0.0 to 6.0).first < 40 }
        assertTrue("$ok su 40", ok >= 37)
    }

    @Test
    fun `quasi mai sicura e sbagliata`() {
        val bad = (1L..60L).count {
            val (err, conf) = walk(it, 7.0, 9.0, 0.0 to 5.0, 4.0 to 0.0)
            err > 60 && conf > 0.8
        }
        assertTrue("$bad su 60", bad <= 2)
    }

    @Test
    fun `letture che si contraddicono abbassano la sicurezza invece di alzarla`() {
        // Dritti verso una fonte a 8 m, con le letture sbagliate di ±swing dB a posizioni alterne
        fun confidence(swing: Double): Double {
            val loc = SourceLocator()
            for (i in 0 until 10) {
                val y = 0.7 * i
                loc.add(0.0, y, 0.0, -60 - 22 * log10(max(8 - y, 0.4)) + (if (i % 2 == 1) swing else -swing), 900L * (i + 1))
            }
            return loc.estimate(0.0, 6.3, -60.0, 9_000)!!.confidence
        }
        val (good, bad) = confidence(0.0) to confidence(12.0)
        assertTrue("coerenti $good, contraddittorie $bad", bad < good)
    }

    @Test
    fun `con pochi passi la freccia non può essere verde`() {
        assertTrue(trustedConfidence(0.95, 9) < 0.55)        // forse
        assertTrue(trustedConfidence(0.95, 14) in 0.55..0.79) // probabile
        assertEquals(0.95, trustedConfidence(0.95, 15), 1e-9)
        assertEquals("non aumenta mai", 0.2, trustedConfidence(0.2, 3), 1e-9)
    }

    @Test
    fun `a telefono fermo non inventa una direzione`() {
        for (seed in 1L..30L) {
            val rnd = Random(seed)
            val loc = SourceLocator()
            // 45° è il confine tra due settori: il tremolio della mano ne riempie due
            for (i in 0 until 60) loc.add(0.0, 0.0, PI / 4 + rnd.nextGaussian() * 0.05, -60 + rnd.nextGaussian() * 4, 500L * i)
            val e = loc.estimate(0.0, 0.0, -60.0, 30_000)
            assertTrue("sicurezza ${e?.confidence}", e == null || e.confidence < 0.3)
        }
    }

    @Test
    fun `con una sola posizione, o dopo tre minuti, non c'è stima`() {
        val loc = SourceLocator()
        loc.add(0.0, 0.0, 0.1, -60.0, 0)
        assertNull(loc.estimate(0.0, 0.0, -60.0, 0))
        loc.add(0.0, 3.0, 0.1, -50.0, 1_000)
        assertTrue(loc.estimate(0.0, 3.0, -60.0, 1_000) != null)
        assertNull(loc.estimate(0.0, 3.0, -60.0, 200_000))
        assertEquals(0, loc.poseCount)
    }
}
