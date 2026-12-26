package it.geiger.segnale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BleClassifierTest {

    @Test
    fun `cuffie Sony riconosciute, stampanti Epson no`() {
        for (n in listOf("WF-1000XM4", "LE_WH-1000XM5", "WF-C500", "WH-CH720N", "WF-SP800N", "WH-XB910N"))
            assertEquals(n, Kind.EARBUDS, BleClassifier.classifyByName(n)?.kind)
        for (n in listOf("WF-2950 Series", "WF-7840 Series", "WF-C5790 Series"))
            assertNull(n, BleClassifier.classifyByName(n))
    }
}
