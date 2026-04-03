package one.wabbit.parsing.grammars

import java.math.BigInteger

fun BigIntLiteral.toBigInteger(): BigInteger = BigInteger(decimal)
