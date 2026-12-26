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

    @Test
    fun `più ci si avvicina più i clic accelerano, e sempre di più`() {
        val c = listOf(-90.0, -80.0, -70.0, -60.0, -50.0, -40.0).map { rssiToClicksPerSecond(it, -60.0) }
        for (i in 1 until c.size) assertTrue("$c", c[i] > c[i - 1] * 1.8)
        assertTrue("lontano: clic radi (${c.first()})", c.first() < 1.5)
        assertTrue("attaccato: raffica (${c.last()})", c.last() > 40)
    }

    @Test
    fun `la vibrazione tace da lontano e si infittisce avvicinandosi`() {
        assertEquals(null, vibrationPeriodMs(4.5, false))
        val p = listOf(4.0, 3.0, 2.0, 1.0).map { vibrationPeriodMs(it, false)!! }
        for (i in 1 until p.size) assertTrue("$p", p[i] < p[i - 1])
        assertEquals(500L, vibrationPeriodMs(1.2, true))
        assertEquals(500L, vibrationPeriodMs(0.1, false))
    }

    @Test
    fun `i disegni per le luci Glyph sono un disco pieno e un anello`() {
        for (n in listOf(13, 25)) {
            val full = glyphDisc(n, 0.0)
            val ring = glyphDisc(n, 0.6)
            assertEquals(n * n, full.size)
            val centre = n * n / 2
            assertEquals(255, full[centre]); assertEquals(0, ring[centre])
            assertEquals("angolo spento", 0, full[0])
            assertEquals("bordo acceso", 255, ring[centre - n / 2])
            assertTrue(ring.count { it > 0 } < full.count { it > 0 })
        }
    }

    @Test
    fun `la scansione Bluetooth si riavvia prima del limite di Android e se tace`() {
        val limite = 5 * 60_000L // misurato: dopo 5 minuti il telefono smette di consegnare letture
        assertFalse("tutto regolare", bleScanNeedsRestart(100_000, 0, 99_000))
        assertTrue("prima del limite", bleScanNeedsRestart(limite - 60_000, 0, limite - 60_000))
        assertTrue("muta da 16 s", bleScanNeedsRestart(100_000, 0, 84_000))
        // Dove non trasmette nessuno: mai più di 5 avvii in 30 s, altrimenti Android blocca tutto
        var avvii = 0
        var avviata = 0L
        for (t in 0L..30_000L step 250) if (bleScanNeedsRestart(t, avviata, 0)) { avvii++; avviata = t }
        assertTrue("$avvii avvii in 30 s", avvii in 1..3)
    }

    @Test
    fun `127 vuol dire misura non disponibile e va scartato`() {
        for (r in listOf(127, 21, -127)) assertTrue("$r", !isRealRssi(r))
        for (r in listOf(-126, -95, -40, -5)) assertTrue("$r", isRealRssi(r))
    }
}
