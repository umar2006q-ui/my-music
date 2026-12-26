package uz.mymusic.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uz.mymusic.app.ui.parsePairing

class PairingTest {
    @Test
    fun acceptsWhatTheBotSends() {
        assertEquals("https://1-2-3-4.sslip.io" to "ABCD234567", parsePairing(" https://1-2-3-4.sslip.io#ABCD234567\n"))
        assertEquals("http://10.0.2.2:8000" to "ABCD234567", parsePairing("http://10.0.2.2:8000/#abcd234567"))
    }

    @Test
    fun refusesPlainHttpAndGarbage() {
        for (bad in listOf("http://evil.example#ABCD234567", "ABCD234567", "https://a.b", "https://a.b/x#ABCD234567", "http://10.0.2.2.evil.com#ABCD234567")) {
            assertNull(bad, parsePairing(bad))
        }
    }
}
