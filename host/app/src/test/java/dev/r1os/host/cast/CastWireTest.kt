package dev.r1os.host.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class CastWireTest {
    @Test
    fun `the bytes are the protobuf's`() {
        val bytes = CastWire.encode(CastMessage("a", "b", "c", "{}"))
        val expected = byteArrayOf(0, 0, 0, 17, 0x08, 0, 0x12, 1, 'a'.code.toByte(), 0x1a, 1, 'b'.code.toByte(), 0x22, 1, 'c'.code.toByte(), 0x28, 0, 0x32, 2, '{'.code.toByte(), '}'.code.toByte())
        assertArrayEquals(expected, bytes)
    }

    @Test
    fun `a message comes back as it went`() {
        // Long enough for a two-byte length, and not ASCII.
        val m = CastMessage("sender-0", "receiver-0", "urn:x", "é".repeat(500))
        val input = ByteArrayInputStream(CastWire.encode(m) + CastWire.encode(m.copy(payload = "2")))
        assertEquals(m, CastWire.read(input))
        assertEquals("2", CastWire.read(input)?.payload)
        assertNull(CastWire.read(input))
    }

    @Test
    fun `fields it doesn't know are passed over`() {
        val bytes = byteArrayOf(0x40, 1, 0x3a, 2, 9, 9, 0x32, 1, 'x'.code.toByte())
        assertEquals("x", CastWire.decode(bytes).payload)
    }

    @Test
    fun `a bad length is refused`() {
        assertThrows(IOException::class.java) { CastWire.read(ByteArrayInputStream(byteArrayOf(0x7f, 0, 0, 0))) }
        assertThrows(IOException::class.java) { CastWire.decode(byteArrayOf(0x32, 50, 1)) }
    }
}
