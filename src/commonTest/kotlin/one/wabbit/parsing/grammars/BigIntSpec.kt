package one.wabbit.parsing.grammars

import kotlin.test.Test
import kotlin.test.assertEquals
import one.wabbit.parsing.charset.CharSet
import one.wabbit.parsing.charset.Topology

class BigIntParserTest : Parser.CharModule() {
    @Test
    fun bigInt_canonicalizes_sign_and_leading_zeroes() {
        with(Topology.charRanges) {
            val parser = Simple.compile(bigInt)

            assertEquals(
                BigIntLiteral("0"),
                parser.parseAll(SimpleInput.StringInput("0000", 0)).orThrow(),
            )
            assertEquals(
                BigIntLiteral("12"),
                parser.parseAll(SimpleInput.StringInput("+0012", 0)).orThrow(),
            )
            assertEquals(
                BigIntLiteral("-12"),
                parser.parseAll(SimpleInput.StringInput("-0012", 0)).orThrow(),
            )
        }
    }

    @Test
    fun bigInt_exposes_exact_int_and_long_conversions() {
        assertEquals(42, BigIntLiteral("42").toInt())
        assertEquals(42L, BigIntLiteral("42").toLong())
        assertEquals(null, BigIntLiteral("999999999999999999999").toIntOrNull())
        assertEquals(null, BigIntLiteral("999999999999999999999").toLongOrNull())
    }
}

private fun <A> SimpleResult<CharSet, Char, A>.orThrow(): A =
    when (this) {
        is SimpleResult.Success -> value
        is SimpleResult.Failure -> error("Expected success, got $this")
    }
