package app.setmusicplayer.core

class InvalidKeyException(message: String) : IllegalArgumentException(message)

/**
 * Fractional index keys for manual ordering (SEMANTICS §5): a port of the
 * well-known `fractional-indexing` algorithm (base 62). Keys compare with plain
 * string comparison.
 */
object Positions {
    const val DIGITS: String = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val ZERO = '0'
    private val SMALLEST_INTEGER = "A" + "0".repeat(26)

    private fun midpoint(a: String, b: String?): String {
        if (b != null && a >= b) throw InvalidKeyException("$a >= $b")
        if (a.lastOrNull() == ZERO || (b != null && b.lastOrNull() == ZERO)) throw InvalidKeyException("trailing zero")
        if (b != null) {
            var n = 0
            while (n < b.length && (if (n < a.length) a[n] else ZERO) == b[n]) n++
            if (n > 0) return b.substring(0, n) + midpoint(a.drop(n), b.substring(n))
        }
        val digitA = if (a.isNotEmpty()) DIGITS.indexOf(a[0]) else 0
        val digitB = if (b != null) DIGITS.indexOf(b[0]) else DIGITS.length
        if (digitB - digitA > 1) return DIGITS[(digitA + digitB + 1) / 2].toString()
        if (b != null && b.length > 1) return b.substring(0, 1)
        return DIGITS[digitA] + midpoint(a.drop(1), null)
    }

    private fun integerLength(head: Char): Int = when (head) {
        in 'a'..'z' -> head - 'a' + 2
        in 'A'..'Z' -> 'Z' - head + 2
        else -> throw InvalidKeyException("invalid key head: $head")
    }

    private fun integerPart(key: String): String {
        val length = integerLength(key[0])
        if (length > key.length) throw InvalidKeyException("invalid key: $key")
        return key.substring(0, length)
    }

    fun validate(key: String) {
        if (key.isEmpty() || key.any { it !in DIGITS }) throw InvalidKeyException("invalid key: $key")
        if (key == SMALLEST_INTEGER) throw InvalidKeyException("invalid key: $key")
        val integer = integerPart(key)
        if (key.substring(integer.length).lastOrNull() == ZERO) throw InvalidKeyException("invalid key: $key")
    }

    fun isValid(key: String): Boolean = try {
        validate(key)
        true
    } catch (_: InvalidKeyException) {
        false
    }

    private fun incrementInteger(x: String): String? {
        val head = x[0]
        val digs = x.substring(1).toCharArray().toMutableList()
        var carry = true
        var i = digs.size - 1
        while (carry && i >= 0) {
            val d = DIGITS.indexOf(digs[i]) + 1
            if (d == DIGITS.length) {
                digs[i] = ZERO
            } else {
                digs[i] = DIGITS[d]
                carry = false
            }
            i--
        }
        if (!carry) return head + digs.joinToString("")
        if (head == 'Z') return "a$ZERO"
        if (head == 'z') return null
        val h = head + 1
        if (h > 'a') digs.add(ZERO) else digs.removeAt(digs.size - 1)
        return h + digs.joinToString("")
    }

    private fun decrementInteger(x: String): String? {
        val head = x[0]
        val digs = x.substring(1).toCharArray().toMutableList()
        var borrow = true
        var i = digs.size - 1
        while (borrow && i >= 0) {
            val d = DIGITS.indexOf(digs[i]) - 1
            if (d == -1) {
                digs[i] = DIGITS.last()
            } else {
                digs[i] = DIGITS[d]
                borrow = false
            }
            i--
        }
        if (!borrow) return head + digs.joinToString("")
        if (head == 'a') return "Z" + DIGITS.last()
        if (head == 'A') return null
        val h = head - 1
        if (h < 'Z') digs.add(DIGITS.last()) else digs.removeAt(digs.size - 1)
        return h + digs.joinToString("")
    }

    /** A key strictly between [a] and [b] (null = open end). */
    fun keyBetween(a: String?, b: String?): String {
        a?.let(::validate)
        b?.let(::validate)
        if (a != null && b != null && a >= b) throw InvalidKeyException("$a >= $b")
        if (a == null) {
            if (b == null) return "a$ZERO"
            val ib = integerPart(b)
            val fb = b.substring(ib.length)
            if (ib == SMALLEST_INTEGER) return ib + midpoint("", fb)
            if (ib < b) return ib
            return decrementInteger(ib) ?: throw InvalidKeyException("cannot decrement any more")
        }
        if (b == null) {
            val ia = integerPart(a)
            val fa = a.substring(ia.length)
            return incrementInteger(ia) ?: (ia + midpoint(fa, null))
        }
        val ia = integerPart(a)
        val fa = a.substring(ia.length)
        val ib = integerPart(b)
        val fb = b.substring(ib.length)
        if (ia == ib) return ia + midpoint(fa, fb)
        val i = incrementInteger(ia) ?: throw InvalidKeyException("cannot increment any more")
        return if (i < b) i else ia + midpoint(fa, null)
    }
}
