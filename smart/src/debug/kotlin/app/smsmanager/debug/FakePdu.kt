package app.smsmanager.debug

import java.io.ByteArrayOutputStream
import java.util.Calendar

/**
 * Builds 3GPP SMS-DELIVER PDUs, the bytes a phone network delivers, so a test message can go through the real
 * receiver. Text is always UCS-2 (works for Hebrew); longer texts are split into concatenated parts.
 */
object FakePdu {
    private const val UCS2_SINGLE = 70 // characters in one UCS-2 part
    private const val UCS2_PART = 67 // characters per part when a 6-byte concatenation header is present

    fun deliver(sender: String, body: String, now: Long = System.currentTimeMillis()): List<ByteArray> {
        val parts = split(body)
        val ref = (now and 0xFF).toInt()
        return parts.mapIndexed { i, text -> part(sender, text, now, if (parts.size > 1) Triple(ref, parts.size, i + 1) else null) }
    }

    private fun split(body: String): List<String> {
        if (body.length <= UCS2_SINGLE) return listOf(body)
        val out = mutableListOf<String>()
        var start = 0
        while (start < body.length) {
            var end = minOf(start + UCS2_PART, body.length)
            if (end < body.length && Character.isHighSurrogate(body[end - 1])) end-- // never split a surrogate pair
            out += body.substring(start, end)
            start = end
        }
        return out
    }

    private fun part(sender: String, text: String, now: Long, concat: Triple<Int, Int, Int>?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x00) // no SMSC address
        out.write(if (concat != null) 0x44 else 0x04) // SMS-DELIVER, no more messages, [user data header]
        writeAddress(out, sender)
        out.write(0x00) // protocol identifier
        out.write(0x08) // data coding: UCS-2
        writeTimestamp(out, now)
        val ud = ByteArrayOutputStream()
        if (concat != null) {
            ud.write(byteArrayOf(0x05, 0x00, 0x03, concat.first.toByte(), concat.second.toByte(), concat.third.toByte()))
        }
        ud.write(text.toByteArray(Charsets.UTF_16BE))
        out.write(ud.size())
        out.write(ud.toByteArray())
        return out.toByteArray()
    }

    private fun writeAddress(out: ByteArrayOutputStream, sender: String) {
        val digits = sender.removePrefix("+")
        if (digits.isNotEmpty() && digits.all(Char::isDigit)) {
            out.write(digits.length)
            out.write(if (sender.startsWith("+")) 0x91 else 0x81)
            val padded = if (digits.length % 2 == 1) digits + "F" else digits
            for (i in padded.indices step 2) {
                out.write((hex(padded[i + 1]) shl 4) or hex(padded[i]))
            }
        } else {
            // Alphanumeric sender ID: GSM 7-bit packed, at most 11 characters.
            val septets = sender.take(11).map(::gsm7)
            val packed = pack7(septets)
            out.write((septets.size * 7 + 3) / 4) // length in semi-octets
            out.write(0xD0)
            out.write(packed)
        }
    }

    private fun hex(c: Char) = if (c == 'F') 0xF else c - '0'

    /** Letters, digits and a few signs map to the same value in the GSM default alphabet; anything else becomes '?'. */
    private fun gsm7(c: Char): Int = when {
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in " !\"#%&'()*+,-./:;<=>?" -> c.code
        c == '@' -> 0x00
        c == '_' -> 0x11
        else -> '?'.code
    }

    private fun pack7(septets: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        var acc = 0
        var bits = 0
        for (s in septets) {
            acc = acc or (s shl bits)
            bits += 7
            while (bits >= 8) {
                out.write(acc and 0xFF)
                acc = acc ushr 8
                bits -= 8
            }
        }
        if (bits > 0) out.write(acc and 0xFF)
        return out.toByteArray()
    }

    /** Service-centre timestamp in local time, swapped semi-octets, time zone written as 0. */
    private fun writeTimestamp(out: ByteArrayOutputStream, now: Long) {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        listOf(
            c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND), 0,
        ).forEach { v -> out.write(((v % 10) shl 4) or (v / 10)) }
    }
}
