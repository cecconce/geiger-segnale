package it.geiger.segnale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

class BearingEstimatorTest {

    /** RSSI simulato con schermatura del corpo: massimo verso [bearing], −2·amp dB alle spalle. */
    private fun rssi(heading: Double, bearing: Double, amp: Double, noise: Double) =
        -60.0 + amp * cos((heading - bearing) * PI / 180) + noise

    /** Rumore deterministico in [-2, 2] dB, così il test dà sempre lo stesso risultato. */
    private val noise = doubleArrayOf(1.7, -1.2, 0.4, -2.0, 1.1, -0.3, 2.0, -1.6, 0.8, -0.9, 1.4, -0.5)

    private fun angleDiff(a: Float, b: Float) = abs(((a - b + 540f) % 360f) - 180f)

    @Test
    fun `un giro con una sola lettura al secondo basta per trovare la direzione`() {
        // È il caso reale misurato sul telefono: ~1 pacchetto/s, giro completo in 12 s.
        val e = BearingEstimator()
        for (i in 0 until 12) {
            val h = i * 30.0
            e.add(h.toFloat(), rssi(h, 120.0, 6.0, noise[i]), 1_000L * i)
        }
        val est = e.estimate(12_000L)
        assertNotNull("con 12 letture in un giro la direzione deve esserci", est)
        assertEquals(0f, angleDiff(est!!.bearingDeg, 120f), 20f)
        assertTrue("6 dB di differenza davanti/dietro: direzione sicura", est.confident)
    }

    @Test
    fun `differenza piccola ma netta dà una direzione probabile, non sicura`() {
        val e = BearingEstimator()
        for (i in 0 until 12) {
            val h = i * 30.0
            e.add(h.toFloat(), rssi(h, 200.0, 1.2, noise[i] * 0.2), 1_000L * i)
        }
        val est = e.estimate(12_000L)
        assertNotNull(est)
        assertFalse(est!!.confident)
        assertEquals(0f, angleDiff(est.bearingDeg, 200f), 20f)
    }

    @Test
    fun `senza giro niente numeri assurdi`() {
        // Bug visto sul telefono: con la bussola ferma i minimi quadrati davano amp=150914 dB.
        val e = BearingEstimator()
        for (i in 0 until 20) e.add(186f + (i % 3) * 0.1f, -40.0 + noise[i % 12], 500L * i)
        val f = e.fit(10_000L)
        assertNotNull(f)
        assertEquals(0.0, f!!.ampDb, 0.0)
    }

    @Test
    fun `direzione corretta anche attraversando il Nord`() {
        val e = BearingEstimator()
        for (i in 0 until 12) {
            val h = (i * 30.0 + 15) % 360
            e.add(h.toFloat(), rssi(h, 350.0, 5.0, noise[i]), 1_000L * i)
        }
        val est = e.estimate(12_000L)
        assertNotNull(est)
        assertEquals(0f, angleDiff(est!!.bearingDeg, 350f), 20f)
    }

    @Test
    fun `se non giri non c'è direzione`() {
        val e = BearingEstimator()
        for (i in 0 until 12) e.add(245f + i % 4, rssi(245.0, 120.0, 6.0, noise[i]), 1_000L * i)
        assertNull(e.estimate(12_000L))
    }

    @Test
    fun `segnale piatto in tutte le direzioni non dà una direzione inventata`() {
        val e = BearingEstimator()
        for (i in 0 until 12) e.add((i * 30).toFloat(), -60.0 + noise[i] * 0.5, 1_000L * i)
        assertNull(e.estimate(12_000L))
    }

    @Test
    fun `le letture vecchie scadono`() {
        val e = BearingEstimator()
        for (i in 0 until 12) {
            val h = i * 30.0
            e.add(h.toFloat(), rssi(h, 120.0, 6.0, noise[i]), 1_000L * i)
        }
        assertNull(e.estimate(60_000L))
    }

    @Test
    fun `dopo il giro la freccia resta per un minuto, poi sparisce`() {
        val e = BearingEstimator()
        for (i in 0 until 12) {
            val h = i * 30.0
            e.add(h.toFloat(), rssi(h, 120.0, 6.0, noise[i]), 1_000L * i)
        }
        val fresh = e.estimate(12_000L)
        assertNotNull(fresh)
        assertFalse(fresh!!.held)
        // poi cammini dritto verso la fonte: tutte le letture nella stessa direzione
        for (i in 0 until 40) e.add(120f, -55.0 + noise[i % 12], 12_000L + 1_000L * i)
        val held = e.estimate(50_000L)
        assertNotNull("la direzione dell'ultimo giro deve restare", held)
        assertTrue(held!!.held)
        assertEquals(fresh.bearingDeg, held.bearingDeg, 0.01f)
        assertNull("dopo un minuto senza un nuovo giro sparisce", e.estimate(80_000L))
    }

    @Test
    fun `i settori coperti seguono le letture`() {
        val e = BearingEstimator()
        e.add(10f, -60.0, 0L)
        e.add(100f, -60.0, 0L)
        val s = e.coveredSectors(0L)
        assertEquals(12, s.size)
        assertEquals(2, s.count { it })
        assertTrue(s[0] && s[3])
    }

    // --- Bussola: deve funzionare col telefono sia piatto sia in piedi davanti a te ---

    @Test
    fun `bussola col telefono piatto rivolto a Est`() {
        // assi del telefono nel mondo (E, N, Su): X = Sud, Y = Est, Z = Su
        val r = floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f)
        assertEquals(90f, headingFromRotation(r), 1f)
    }

    @Test
    fun `bussola col telefono in piedi rivolto a Est`() {
        // X = Sud, Y = Su, Z = Ovest (lo schermo guarda te, il retro guarda Est)
        val r = floatArrayOf(0f, 0f, -1f, -1f, 0f, 0f, 0f, 1f, 0f)
        assertEquals(90f, headingFromRotation(r), 1f)
    }

    @Test
    fun `bussola col telefono in piedi rivolto a Nord`() {
        // X = Est, Y = Su, Z = Sud
        val r = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        assertEquals(0f, angleDiff(headingFromRotation(r), 0f), 1f)
    }
}
