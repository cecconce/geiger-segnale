package it.geiger.segnale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

class StepTrackerTest {

    private fun feed(seconds: Double, heading: Double = 0.0, accel: (Double) -> Double) = StepTracker().also { s ->
        for (i in 0 until (seconds * 50).toInt()) s.onAccel(0f, 0f, accel(i / 50.0).toFloat(), 1_000L + i * 20, heading)
    }

    @Test
    fun `conta i passi e va nella direzione del telefono`() {
        val rnd = Random(1)
        val s = feed(10.0, heading = PI / 2) { 9.81 + 1.5 * sin(2 * PI * 1.8 * it) + rnd.nextGaussian() * 0.15 }
        assertTrue("${s.steps} passi, attesi circa 18", s.steps in 16..19)
        assertTrue("est ${s.x} m", s.x in 6.0..15.0)
        assertEquals(0.0, s.y, 0.01)
    }

    @Test
    fun `fermo in mano o alzato una volta non conta passi`() {
        val rnd = Random(2)
        assertEquals(0, feed(10.0) { 9.81 + rnd.nextGaussian() * 0.25 }.steps)
        assertEquals(0, feed(10.0) { 9.81 + 4 * exp(-((it - 3) / 0.15).pow(2)) - 4 * exp(-((it - 3.4) / 0.15).pow(2)) }.steps)
    }

    @Test
    fun `la direzione è la stessa col telefono piatto e in piedi`() {
        val est = PI / 2
        assertEquals(est, headingFromRotation(floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f)), 1e-6)
        assertEquals(est, headingFromRotation(floatArrayOf(0f, 0f, -1f, -1f, 0f, 0f, 0f, 1f, 0f)), 1e-6)
        assertEquals(0.0, headingFromRotation(floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)), 1e-6)
    }
}
