package dev.r1os.host.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** One message of the Cast protocol: JSON between two named ends, on a namespace. */
data class CastMessage(val source: String, val destination: String, val namespace: String, val payload: String)

/**
 * The Cast protocol's framing: a big-endian length, then a `CastMessage` protobuf (Chromium's cast_channel.proto). Its few
 * fields are written and read by hand, so the host needs no protobuf library.
 */
object CastWire {
    /** Bigger than anything a receiver sends (Chromium's own limit is 64 KB). */
    private const val MAX = 1 shl 20

    fun encode(m: CastMessage): ByteArray {
        val body = ByteArrayOutputStream()
        fun varint(v: Int) {
            var n = v
            while (n and 0x7f.inv() != 0) {
                body.write(n and 0x7f or 0x80)
                n = n ushr 7
            }
            body.write(n)
        }
        fun number(field: Int, v: Int) {
            varint(field shl 3)
            varint(v)
        }
        fun string(field: Int, s: String) {
            val b = s.toByteArray()
            varint(field shl 3 or 2)
            varint(b.size)
            body.write(b)
        }
        number(1, 0) // protocol_version: CASTV2_1_0
        string(2, m.source)
        string(3, m.destination)
        string(4, m.namespace)
        number(5, 0) // payload_type: STRING
        string(6, m.payload)
        val n = body.size()
        return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + body.toByteArray()
    }

    /** The next message, waiting for it; null at the end of the stream. A binary one (nothing here asks for one) has an empty payload. */
    fun read(input: InputStream): CastMessage? {
        val data = DataInputStream(input)
        val size = try { data.readInt() } catch (e: EOFException) { return null }
        if (size !in 0..MAX) throw IOException("a Cast message of $size bytes")
        return decode(ByteArray(size).also { data.readFully(it) })
    }

    fun decode(b: ByteArray): CastMessage {
        var at = 0
        fun byte(): Int = if (at < b.size) b[at++].toInt() and 0xff else throw IOException("a Cast message cut short")
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (shift < 64) {
                val x = byte()
                v = v or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return v
                shift += 7
            }
            throw IOException("a Cast message with a bad number")
        }
        fun take(n: Long): Int {
            if (n < 0 || n > b.size - at) throw IOException("a Cast message cut short")
            return at.also { at += n.toInt() }
        }
        val text = HashMap<Int, String>()
        while (at < b.size) {
            val key = varint().toInt()
            when (key and 7) {
                0 -> varint()
                1 -> take(8)
                2 -> {
                    val n = varint()
                    val from = take(n)
                    if (key ushr 3 in 2..6) text[key ushr 3] = String(b, from, n.toInt())
                }
                5 -> take(4)
                else -> throw IOException("a Cast message with a field of type ${key and 7}")
            }
        }
        return CastMessage(text[2].orEmpty(), text[3].orEmpty(), text[4].orEmpty(), text[6].orEmpty())
    }
}
