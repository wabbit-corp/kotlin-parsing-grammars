package one.wabbit.parsing.grammars

import kotlin.jvm.JvmInline
import one.wabbit.parsing.charset.CharSet

@JvmInline
value class BigIntLiteral(val decimal: String) {
    init {
        require(decimal.isCanonicalDecimal()) { "BigIntLiteral must be canonical: $decimal" }
    }

    fun toInt(): Int = decimal.toInt()

    fun toLong(): Long = decimal.toLong()

    fun toIntOrNull(): Int? = decimal.toIntOrNull()

    fun toLongOrNull(): Long? = decimal.toLongOrNull()

    override fun toString(): String = decimal

    companion object {
        fun parse(signum: Int, digits: String): BigIntLiteral {
            require(signum == -1 || signum == 1) { "signum must be -1 or 1" }
            require(digits.isNotEmpty()) { "digits must not be empty" }
            require(digits.all(Char::isDigit)) { "digits must be decimal" }

            val normalizedDigits = digits.trimStart('0')
            if (normalizedDigits.isEmpty()) {
                return BigIntLiteral("0")
            }

            return if (signum < 0) {
                BigIntLiteral("-$normalizedDigits")
            } else {
                BigIntLiteral(normalizedDigits)
            }
        }
    }
}

private fun String.isCanonicalDecimal(): Boolean {
    if (isEmpty()) {
        return false
    }

    val unsigned =
        if (startsWith('-')) {
            if (length == 1) {
                return false
            }
            substring(1)
        } else {
            if (startsWith('+')) {
                return false
            }
            this
        }

    if (!unsigned.all(Char::isDigit)) {
        return false
    }

    if (unsigned == "0") {
        return this == "0"
    }

    return !unsigned.startsWith('0')
}

val Parser.CharModule.bigInt: Parser<CharSet, Char, BigIntLiteral>
    get() {
        val digit = terminal(CharSet.digit)
        val signum = char('+').ignore(1) or char('-').ignore(-1) or ok(1)

        return (signum + digit.many1.string)
            .map { (sign, digits) -> BigIntLiteral.parse(sign, digits) }
            .named("integer")
    }
