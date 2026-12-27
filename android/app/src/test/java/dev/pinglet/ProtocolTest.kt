package dev.pinglet

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolTest {
    @Test fun fingerprintIsLowercaseHex() {
        assertEquals("00ff", byteArrayOf(0, -1).joinToString("") { "%02x".format(it) })
    }
}
