package it.geiger.segnale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProximityTest {

    @Test
    fun `alla potenza di riferimento la distanza è 1 m, 22 dB in meno sono 10 m`() {
        assertEquals(1.0, rssiToMeters(-60.0, -60.0), 1e-9)
        assertEquals(10.0, rssiToMeters(-82.0, -60.0), 1e-9) // n = 2,2 → 22 dB per decade
    }

    @Test
    fun `la distanza resta tra 10 cm e 30 m`() {
        assertEquals(0.1, rssiToMeters(-20.0, -60.0), 1e-9)
        assertEquals(30.0, rssiToMeters(-120.0, -60.0), 1e-9)
    }

    @Test
    fun `l'allarme ha l'isteresi e non sfarfalla al confine`() {
        assertFalse("a 0,9 m non scatta ancora", updateVeryClose(false, 0.9))
        assertTrue("sotto 0,8 m scatta", updateVeryClose(false, 0.7))
        assertTrue("una volta scattato resta fino a 1,3 m", updateVeryClose(true, 1.2))
        assertFalse("oltre 1,3 m si spegne", updateVeryClose(true, 1.4))
    }

    @Test
    fun `il filtro di Kalman parte dalla prima misura e smorza un picco isolato`() {
        val k = RssiKalman()
        assertEquals(-60.0, k.update(-60.0), 1e-9)
        repeat(20) { k.update(-60.0) }
        val dopoPicco = k.update(-40.0)
        assertTrue("si muove verso il picco ma meno della metà: $dopoPicco", dopoPicco > -60.0 && dopoPicco < -50.0)
    }
}
