package one.wabbit.parsing.grammars

import one.wabbit.formatting.escapeJavaString
import one.wabbit.parsing.charset.CharSet
import one.wabbit.parsing.charset.SetLike1
import one.wabbit.parsing.charset.Topology

interface SimpleInput<out S : Any> {
    val position: Int
    val current: S?

    fun advance(): Pair<SimpleInput<S>, S>?

    fun take(n: Int): Pair<SimpleInput<S>, List<S>>

    data class StringInput(
        val string: String,
        val index: Int,
        val line: Int = 1,
        val column: Int = 1,
    ) : SimpleInput<Char> {
        override val position: Int
            get() = index

        override val current: Char?
            get() = if (index < string.length) string[index] else null

        override fun advance(): Pair<StringInput, Char>? {
            if (index < string.length) {
                val c = string[index]
                val newLine = if (c == '\n') line + 1 else line
                val newColumn = if (c == '\n') 1 else column + 1
                return StringInput(string, index + 1, newLine, newColumn) to c
            }
            return null
        }

        override fun take(n: Int): Pair<StringInput, List<Char>> {
            var current = this
            val result = mutableListOf<Char>()
            repeat(n) {
                current.advance()?.let { (newInput, c) ->
                    current = newInput
                    result.add(c)
                }
            }
            return current to result
        }

        override fun toString(): String {
            val cutOff = string.substring(index, minOf(string.length, index + 20))
            return "StringInput(\"${escapeJavaString(cutOff, true)}...\")"
        }

        fun getErrorSnippet(): String {
            val start = string.lastIndexOf('\n', index - 1) + 1
            val end = string.indexOf('\n', index).let { if (it == -1) string.length else it }
            val lineText = string.substring(start, end)
            val pointer = " ".repeat(column - 1) + "^"
            return "$lineText\n$pointer"
        }
    }
}

sealed interface Path {
    data class Named(val name: String, val path: Path) : Path {
        override fun toString(): String = "$name> $path"
    }

    data class Error(val message: String) : Path

    data class Transformed(
        val originalPath: Path,
        val operationName: String, // e.g., "map", "ignore", "capture", "flatMap"
    ) : Path {
        override fun toString(): String = "$operationName > ($originalPath)"
    }

    data class Choice(val paths: List<Path>) : Path {
        override fun toString(): String = paths.joinToString(" | ", "(", ")") { "$it" }
    }

    data class Terminal(val symbol: String) : Path {
        override fun toString(): String = "$symbol"
    }

    data class Star(val path: Path) : Path {
        override fun toString(): String = "($path)*"
    }

    data class Plus(val path: Path) : Path {
        override fun toString(): String = "($path)+"
    }

    data class Optional(val path: Path) : Path {
        override fun toString(): String = "?> $path"
    }

    //    data class Map(val path: Path) : Path {
    //        override fun toString(): String = "$path"
    //    }
    // FIXME: left and right
    data class FlatMap(val path: Path) : Path {
        override fun toString(): String = "$path"
    }

    data class Capture(val path: Path) : Path {
        override fun toString(): String = "C> $path"
    }

    data class CaptureString(val path: Path) : Path {
        override fun toString(): String = "C> $path"
    }
}

sealed interface SimpleResult<Set : Any, S : Any, out A> {
    data class Success<Set : Any, S : Any, out A>(
        val value: A,
        val newInput: SimpleInput<S>,
        val farthestPosition: Int,
    ) : SimpleResult<Set, S, A> {
        fun <B> mapResult(f: (A) -> B): Success<Set, S, B> =
            Success(f(value), newInput, farthestPosition)
    }

    data class Failure<Set : Any, S : Any>(
        val failurePath: Path,
        val failedAt: SimpleInput<*>,
        val expectedChars: Set?,
        val farthestPosition: Int,
    ) : SimpleResult<Set, S, Nothing> {
        fun mapPath(f: (Path) -> Path): Failure<Set, S> =
            Failure(f(failurePath), failedAt, expectedChars, farthestPosition)
    }
}

fun interface Simple<Set : Any, S : Any, out A> {
    fun parse(input: SimpleInput<S>): SimpleResult<Set, S, A>

    fun parseAll(input: SimpleInput<S>): SimpleResult<Set, S, A> =
        when (val result = parse(input)) {
            is SimpleResult.Success -> {
                val r = result.newInput.advance()
                if (r == null) {
                    result
                } else {
                    SimpleResult.Failure(
                        Path.Error("Expected end of input"),
                        result.newInput,
                        null,
                        result.newInput.position,
                    )
                }
            }
            is SimpleResult.Failure -> result
        }

    companion object {
        context(setLike1Context: SetLike1<Sym, Set>)
        @Suppress("UNCHECKED_CAST")
        fun <Set : Any, Sym : Any, Result> compile(
            baseParser: Parser<Set, Sym, Result>
        ): Simple<Set, Sym, Result> {
            return when (baseParser) {
                is Parser.Epsilon -> {
                    Simple { s -> SimpleResult.Success(Unit as Result, s, s.position) }
                }
                is Parser.Error -> {
                    Simple { s ->
                        SimpleResult.Failure(Path.Error(baseParser.message), s, null, s.position)
                    }
                }
                is Parser.Terminal<*, *> -> {
                    Simple { input ->
                        val set = baseParser.symbol as Set

                        val currentSymbol =
                            input.current
                                ?: return@Simple SimpleResult.Failure(
                                    Path.Terminal(set.toString()),
                                    input,
                                    set,
                                    input.position,
                                )

                        if (setLike1Context.contains(set, currentSymbol)) {
                            val (s1, c1) = input.advance() ?: error("impossible")
                            SimpleResult.Success(c1 as Result, s1, s1.position)
                        } else {
                            SimpleResult.Failure(
                                Path.Terminal(baseParser.symbol.toString()),
                                input,
                                set,
                                input.position,
                            )
                        }
                    }
                }

                is Parser.Delay -> {
                    Simple { s -> compile(baseParser.thunk.value).parse(s) }
                }

                is Parser.Ignore<Set, Sym> -> {
                    val ignoredParser = compile(baseParser.parser)
                    Simple { input ->
                        when (val result = ignoredParser.parse(input)) {
                            is SimpleResult.Success -> result.mapResult { Unit as Result }
                            is SimpleResult.Failure ->
                                result.mapPath { Path.Transformed(it, "ignore") }
                        }
                    }
                }
                is Parser.Map<Set, Sym, *, Result> -> {
                    val mappedParser = compile(baseParser.parser)
                    Simple { input ->
                        when (val result = mappedParser.parse(input)) {
                            is SimpleResult.Success ->
                                result.mapResult { (baseParser.transform as (Any?) -> Result)(it) }
                            is SimpleResult.Failure ->
                                result.mapPath { Path.Transformed(it, "map") }
                        }
                    }
                }
                is Parser.FlatMap<Set, Sym, *, Result> -> {
                    val lhsParser = compile(baseParser.parser)
                    Simple { input ->
                        when (val lhsResult = lhsParser.parse(input)) {
                            is SimpleResult.Success -> {
                                val rhsParser =
                                    compile(
                                        (baseParser.f as (Any?) -> Parser<Set, Sym, Result>)(
                                            lhsResult.value
                                        )
                                    )
                                rhsParser.parse(lhsResult.newInput)
                            }
                            is SimpleResult.Failure -> lhsResult.mapPath { Path.FlatMap(it) }
                        }
                    }
                }
                is Parser.Filter<Set, Sym, Result> -> {
                    val filteredParser = compile(baseParser.parser)
                    Simple { input ->
                        when (val result = filteredParser.parse(input)) {
                            is SimpleResult.Success -> {
                                val errorMessage = baseParser.error(result.value)
                                if (errorMessage == null) {
                                    SimpleResult.Success(result.value, result.newInput, result.farthestPosition)
                                } else {
                                    // attach a strong terminal so it shows as "expected : ..." cleanly
                                    SimpleResult.Failure(
                                        Path.Error(errorMessage),
                                        result.newInput,
                                        /* expectedChars = */ null,
                                        result.farthestPosition,
                                    )
                                }
                            }
                            is SimpleResult.Failure -> result
                        }
                    }
                }

                is Parser.NotFollowedBy -> {
                    val baseP = compile(baseParser.parser)
                    val notP = compile(baseParser.andNot)

                    Simple { input ->
                        when (val baseR = baseP.parse(input)) {
                            is SimpleResult.Success -> {
                                when (val notR = notP.parse(baseR.newInput)) {
                                    is SimpleResult.Success -> SimpleResult.Failure(
                                        Path.Error("NotFollowedBy failed: unexpected input"),
                                        notR.newInput,
                                        null,
                                        notR.farthestPosition,
                                    )
                                    is SimpleResult.Failure -> baseR
                                }
                            }
                            is SimpleResult.Failure -> baseR
                        }
                    }
                }

                is Parser.Choice -> {
                    val parsers = baseParser.list.map { compile(it) }
                    Simple { input ->
                        val errors = ArrayList<SimpleResult.Failure<Set, Sym>>(parsers.size)
                        var bestFar = -1

                        for (p in parsers) {
                            when (val r = p.parse(input)) {
                                is SimpleResult.Success -> {
                                    val far = maxOf(bestFar, r.farthestPosition)
                                    return@Simple SimpleResult.Success(r.value, r.newInput, far)
                                }
                                is SimpleResult.Failure -> {
                                    errors += r
                                    if (r.farthestPosition > bestFar) bestFar = r.farthestPosition
                                }
                            }
                        }

                        // All alternatives failed. Keep only failures at the deepest
                        // farthestPosition.
                        val deepest = errors.maxOf { it.farthestPosition }
                        val atDeepest = errors.filter { it.farthestPosition == deepest }

                        // Union expected sets from the deepest failures (if any provided one).
                        val expected: Set? =
                            atDeepest
                                .mapNotNull { it.expectedChars }
                                .fold<Set?, Set?>(null) { acc, s ->
                                    if (acc == null) {
                                        s
                                    } else if (s == null) {
                                        acc
                                    } else {
                                        setLike1Context.union(acc, s)
                                    }
                                }

                        // Pick a deterministic failedAt: the one with the max failedAt.position
                        // among deepest.
                        val pick = atDeepest.maxByOrNull { it.failedAt.position }!!

                        SimpleResult.Failure(
                            Path.Choice(
                                atDeepest.map { it.failurePath }
                            ), // keep only deepest paths
                            pick.failedAt,
                            expected,
                            deepest,
                        )
                    }
                }

                is Parser.Sequence<Set, Sym, *, *> -> {
                    val lhsParser = compile(baseParser.left)
                    val rhsParser = compile(baseParser.right)
                    Simple { input ->
                        when (val l = lhsParser.parse(input)) {
                            is SimpleResult.Success -> {
                                when (val r = rhsParser.parse(l.newInput)) {
                                    is SimpleResult.Success -> {
                                        val far = maxOf(l.farthestPosition, r.farthestPosition)
                                        SimpleResult.Success(
                                            (l.value to r.value) as Result,
                                            r.newInput,
                                            far,
                                        )
                                    }
                                    is SimpleResult.Failure -> r.mapPath { Path.Transformed(it, "then-right") }
                                }
                            }
                            is SimpleResult.Failure -> l.mapPath { Path.Transformed(it, "then-left") }
                        }
                    }
                }

                is Parser.ZipLeft<Set, Sym, *, *> -> {
                    val lhsParser = compile(baseParser.left)
                    val rhsParser = compile(baseParser.right)
                    Simple { input ->
                        when (val l = lhsParser.parse(input)) {
                            is SimpleResult.Success -> {
                                when (val r = rhsParser.parse(l.newInput)) {
                                    is SimpleResult.Success -> {
                                        val far = maxOf(l.farthestPosition, r.farthestPosition)
                                        SimpleResult.Success(l.value as Result, r.newInput, far)
                                    }
                                    is SimpleResult.Failure -> r.mapPath { Path.Transformed(it, "zipLeft.right") }
                                }
                            }
                            is SimpleResult.Failure -> l.mapPath { Path.Transformed(it, "zipLeft.left") }
                        }
                    }
                }

                is Parser.ZipRight<Set, Sym, *, *> -> {
                    val lhsParser = compile(baseParser.left)
                    val rhsParser = compile(baseParser.right)
                    Simple { s ->
                        when (val l = lhsParser.parse(s)) {
                            is SimpleResult.Success -> {
                                when (val r = rhsParser.parse(l.newInput)) {
                                    is SimpleResult.Success -> {
                                        val far = maxOf(l.farthestPosition, r.farthestPosition)
                                        SimpleResult.Success(r.value as Result, r.newInput, far)
                                    }
                                    is SimpleResult.Failure -> r.mapPath { Path.Transformed(it, "zipRight.right") }
                                }
                            }
                            is SimpleResult.Failure -> l.mapPath { Path.Transformed(it, "zipRight.left") }
                        }
                    }
                }

                is Parser.Optional<Set, Sym, *> -> {
                    val parser = compile(baseParser.parser)
                    Simple { input ->
                        when (val result = parser.parse(input)) {
                            is SimpleResult.Success -> result.mapResult { result.value as Result }
                            is SimpleResult.Failure ->
                                SimpleResult.Success(null as Result, input, result.farthestPosition)
                        }
                    }
                }

                is Parser.Test<Set, Sym, *> -> {
                    val parser = compile(baseParser.parser)
                    Simple { input ->
                        when (val result = parser.parse(input)) {
                            is SimpleResult.Success -> result.mapResult { true as Result }
                            is SimpleResult.Failure ->
                                SimpleResult.Success(
                                    false as Result,
                                    input,
                                    result.farthestPosition,
                                )
                        }
                    }
                }

                is Parser.Capture<Set, Sym, *> -> {
                    // We know that Result >: List<Sym>
                    fun upcast(list: List<Sym>): Result = list as Result

                    val p0 = compile(baseParser.parser)
                    Simple { s ->
                        when (val result = p0.parse(s)) {
                            is SimpleResult.Success -> {
                                val len = result.newInput.position - s.position
                                val (newInput, symbols) = s.take(len)
                                SimpleResult.Success(
                                    upcast(symbols),
                                    newInput,
                                    result.newInput.position,
                                )
                            }
                            is SimpleResult.Failure -> result.mapPath(Path::Capture)
                        }
                    }
                }
                is Parser.CaptureString<*> -> {
                    // We know that Char = Sym and CharSet = Set
                    // Since we are consuming Syms

                    with(Topology.charRanges) {
                        val p0 = compile(baseParser.parser)

                        Simple { s ->
                            val result =
                                p0.parse(s as SimpleInput<Char>) as SimpleResult<Set, Sym, Any?>

                            when (result) {
                                is SimpleResult.Success -> {
                                    val length = result.newInput.position - s.position
                                    val (newInput, chars) = s.take(length)
                                    SimpleResult.Success(
                                        chars.joinToString("") as Result,
                                        newInput as SimpleInput<Sym>,
                                        result.newInput.position,
                                    )
                                }
                                is SimpleResult.Failure -> result.mapPath(Path::CaptureString)
                            }
                        }
                    }
                }

                is Parser.Star<Set, Sym, *> -> {
                    val parser = compile(baseParser.parser)
                    Simple { input ->
                        val list = mutableListOf<Any?>()
                        var s1 = input
                        var far = input.position
                        while (true) {
                            when (val r = parser.parse(s1)) {
                                is SimpleResult.Success -> {
                                    if (r.newInput == s1) break // epsilon; avoid infinite loop
                                    list.add(r.value)
                                    s1 = r.newInput
                                    far = maxOf(far, r.farthestPosition)
                                }
                                is SimpleResult.Failure -> {
                                    far = maxOf(far, r.farthestPosition)
                                    break
                                }
                            }
                        }
                        SimpleResult.Success(list as Result, s1, far)
                    }
                }

                is Parser.Plus<Set, Sym, *> -> {
                    val parser = compile(baseParser.parser)
                    Simple { input ->
                        val list = mutableListOf<Any?>()
                        var s1 = input
                        var far = input.position
                        while (true) {
                            when (val r = parser.parse(s1)) {
                                is SimpleResult.Success -> {
                                    if (r.newInput == s1) {
                                        // Consumed epsilon; reject PLUS to avoid infinite loop
                                        if (list.isEmpty()) {
                                            return@Simple SimpleResult.Failure(
                                                Path.Plus(Path.Error("consumed epsilon")),
                                                s1,
                                                null,
                                                far,
                                            )
                                        }
                                        break
                                    }
                                    list.add(r.value)
                                    s1 = r.newInput
                                    far = maxOf(far, r.farthestPosition)
                                }
                                is SimpleResult.Failure -> {
                                    if (list.isEmpty()) {
                                        return@Simple SimpleResult.Failure(
                                            Path.Plus(r.failurePath),
                                            r.failedAt,
                                            r.expectedChars,
                                            r.farthestPosition,
                                        )
                                    }
                                    far = maxOf(far, r.farthestPosition)
                                    break
                                }
                            }
                        }
                        @Suppress("UNCHECKED_CAST")
                        SimpleResult.Success(list as Result, s1, far)
                    }
                }

                is Parser.Named -> {
                    val p0 = compile(baseParser.parser)
                    Simple { s ->
                        val r = p0.parse(s)
                        val next =
                            "\"" +
                                escapeJavaString(s.toString().take(30), doubleQuoted = true) +
                                "\""
                        when (r) {
                            is SimpleResult.Success -> {
                                if (baseParser.debug)
                                    println(
                                        "+ ${baseParser.name} at <$next> resulting in ${r.value}"
                                    )
                                SimpleResult.Success(
                                    r.value as Result,
                                    r.newInput,
                                    r.farthestPosition,
                                )
                            }
                            is SimpleResult.Failure -> {
                                if (baseParser.debug) {
                                    val readPos =
                                        "\"" +
                                            escapeJavaString(
                                                r.failedAt.toString().take(30),
                                                doubleQuoted = true,
                                            ) +
                                            "\""
                                    println(
                                        "- ${baseParser.name} at <$next> via ${r.failurePath} at <$readPos>"
                                    )
                                }
                                SimpleResult.Failure(
                                    if (baseParser.opaque) Path.Terminal(baseParser.name)
                                    else Path.Named(baseParser.name, r.failurePath),
                                    r.failedAt,
                                    r.expectedChars,
                                    r.farthestPosition,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

fun <A> Simple<CharSet, Char, A>.parse(s: String): SimpleResult<CharSet, Char, A> =
    parse(SimpleInput.StringInput(s, 0))

private fun Path.flattenBreadcrumbs(into: MutableList<String>) {
    when (this) {
        is Path.Named -> {
            into += name
            path.flattenBreadcrumbs(into)
        }
        is Path.Transformed -> {
            into += operationName
            originalPath.flattenBreadcrumbs(into)
        }
        is Path.Choice -> {
            // Choices fan out; we summarize each arm’s head
            val heads = paths.map { it.head() }
            into += heads.joinToString(" | ")
        }
        is Path.Star -> path.flattenBreadcrumbs(into)
        is Path.Plus -> path.flattenBreadcrumbs(into)
        is Path.Optional -> path.flattenBreadcrumbs(into)
        is Path.Capture -> path.flattenBreadcrumbs(into)
        is Path.CaptureString -> path.flattenBreadcrumbs(into)
        is Path.Terminal -> into += symbol
        is Path.Error -> into += message
        is Path.FlatMap -> path.flattenBreadcrumbs(into) // TODO: review this
    }
}

private fun Path.head(): String = when (this) {
    is Path.Named -> name
    is Path.Transformed -> operationName
    is Path.Terminal -> symbol
    is Path.Error -> "error"
    is Path.Choice -> paths.firstOrNull()?.head() ?: "choice"
    is Path.Star -> path.head()
    is Path.Plus -> path.head()
    is Path.Optional -> path.head()
    is Path.Capture -> path.head()
    is Path.CaptureString -> path.head()
    is Path.FlatMap -> path.head() // TODO: review this
}

// Useful when expected chars is a CharSet; otherwise fallback to toString()
private fun renderExpectedSet(expected: Any?, cap: Int = 8): String =
    when (expected) {
        is CharSet -> expected.toString() // If CharSet exposes a nicer API, swap here.
        null -> "<?>"
        else -> expected.toString()
    }

// Renders the “got” symbol if we can get it (Char case), else shows “<eof>” or “<?>”
private fun gotSymbol(input: SimpleInput<*>): String {
    val c = input.current ?: return "<eof>"
    return when (c) {
        is Char -> "'${escapeJavaString(c.toString(), true)}'"
        else -> c.toString()
    }
}

/**
 * Formats a Failure into a readable multi-line diagnostic:
 *   - line:column and absolute index (when input is StringInput)
 *   - a source snippet with caret
 *   - got vs expected
 *   - context breadcrumbs from Path
 *
 * Works for any Sym/Set; shows the best effort if positions/snippets are unavailable.
 */
fun <Set : Any, Sym : Any> SimpleResult.Failure<Set, Sym>.pretty(): String {
    val crumbs = mutableListOf<String>()
    failurePath.flattenBreadcrumbs(crumbs)

    val where = buildString {
        val si = failedAt as? SimpleInput.StringInput
        if (si != null) {
            append("at line ")
            append(si.line)
            append(", column ")
            append(si.column)
            append(" (index ")
            append(si.index)
            append(")")
        } else {
            append("at position ").append(failedAt.position)
        }
    }

    val snippet = (failedAt as? SimpleInput.StringInput)?.getErrorSnippet()

    val expectedStr = renderExpectedSet(expectedChars)
    val gotStr = gotSymbol(failedAt)

    return buildString {
        appendLine("Parse error $where:")
        if (snippet != null) {
            appendLine(snippet)
        }
        appendLine("got      : $gotStr")
        appendLine("expected : $expectedStr")
        appendLine("context  : ${crumbs.joinToString(" > ")}")
        // This is often useful when your “deepest” is not the same as current failedAt
        appendLine("farthest : $farthestPosition")
        // For debugging: raw path if you want (comment out if too noisy)
        // appendLine("path     : $failurePath")
    }
}

/**
 * Convenience: parse‑all or throw with a pretty message.
 */
fun <A> Simple<CharSet, Char, A>.parseOrThrow(input: String): A {
    return when (val r = parseAll(SimpleInput.StringInput(input, 0))) {
        is SimpleResult.Success -> r.value
        is SimpleResult.Failure -> error(r.pretty())
    }
}
