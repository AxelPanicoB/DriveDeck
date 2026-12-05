package dev.caraalink.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class RedactTest {
    @Test fun macKeepsLastByte() =
        assertEquals("BT_ADDR XX:XX:XX:XX:XX:34 ok", DiagnosticLogger.redact("BT_ADDR 00:0D:A4:5A:3F:34 ok"))

    @Test fun emailAndPhoneGo() =
        assertEquals("mail [correo] tel [número]", DiagnosticLogger.redact("mail someone@example.com tel +524421234567"))

    @Test fun timestampsAndHexStay() {
        val line = "2026-12-03T17:03:16.873  [car-session] QD RX raw #6 (512 bytes): 35 41 35 41 00 00 00 76 pid 13087 1.0697631835938"
        assertEquals(line, DiagnosticLogger.redact(line))
    }
}
