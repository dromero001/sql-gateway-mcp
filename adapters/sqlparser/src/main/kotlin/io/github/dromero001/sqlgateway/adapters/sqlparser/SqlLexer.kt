package io.github.dromero001.sqlgateway.adapters.sqlparser

/**
 * Cuts a statement into strings, quoted names, comments, words and symbols exactly as its engine does, and refuses
 * text whose pieces depend on a setting, a version or a construct of another engine (ADR 2). The parser then sees
 * only text that every reader cuts in the same place, so it can no longer take a statement for part of a string.
 * One function per kind of piece, hence their number.
 */
@Suppress("TooManyFunctions")
internal class SqlLexer(
    private val sql: String,
    private val rules: Quoting,
) {
    private enum class Piece { NAME, SYMBOL, OTHER }

    private data class Token(
        val piece: Piece,
        val text: String,
        val quoted: Boolean = false,
    )

    private val out = StringBuilder()
    private val tokens = mutableListOf<Token>()
    private var at = 0
    private var conditional = false
    private var ambiguousDashes = false

    fun run(): SqlText.Read {
        while (at < sql.length) {
            val before = at
            step()
            check(at > before) { "the lexer did not move past position $before" }
        }
        val names = tokens.filter { it.piece == Piece.NAME }
        val called = tokens.zipWithNext().filter { (name, next) -> name.piece == Piece.NAME && next.isSymbol("(") }
        return SqlText.Read(
            rewritten = out.toString(),
            names = names.filter { it.quoted || it.text.uppercase() !in reserved }.mapTo(mutableSetOf()) { it.text },
            calls = called.mapTo(mutableSetOf()) { it.first.text },
            strayVerb =
                names
                    .firstOrNull { rules.statementsWithoutSemicolon && !it.quoted && it.text.uppercase() in verbs }
                    ?.text
                    ?.uppercase(),
            nextValue =
                rules.nextValueAsColumn &&
                    tokens.zipWithNext().any { (dot, name) ->
                        dot.isSymbol(".") && name.piece == Piece.NAME && name.text.equals("nextval", ignoreCase = true)
                    },
            rowsAsDocument =
                tokens.zipWithNext().any { (first, second) ->
                    first.isWord("FOR") && (second.isWord("JSON") || second.isWord("XML"))
                },
            tableCommand = tokens.any { it.isWord("TABLE") },
            conditionalComment = conditional,
            ambiguousDashes = ambiguousDashes,
        )
    }

    /** One line per kind of piece: a table, not a tree of decisions. */
    @Suppress("CyclomaticComplexMethod")
    private fun step() {
        val char = sql[at]
        when {
            char in whitespace -> copy(1)
            sql.startsWith("--", at) -> lineComment()
            sql.startsWith("/*", at) -> blockComment()
            char == '\'' -> string()
            char == '"' -> quotedName('"', backslash = rules.backslashMayEscape)
            char == '`' -> backtick()
            char == '[' -> bracket()
            char in '0'..'9' -> number()
            char == '$' && dollarQuote.matchesAt(sql, at) -> uncertain("dollar-quoted strings ($$…$$) are not accepted")
            isNameStart(char) -> word()
            char == '#' -> hash()
            char.isISOControl() || char.code > ASCII || char == '\\' -> uncertain("unexpected character ${show(char)}")
            else -> symbol(char)
        }
    }

    private fun lineComment() {
        val after = sql.getOrNull(at + 2)
        val readAsComment = after == null || after.isWhitespace() || after.isISOControl()
        if (rules.mysqlComments && !readAsComment) {
            ambiguousDashes = true
        }
        val end = sql.indexOf('\n', at).let { if (it < 0) sql.length else it }
        val comment = sql.substring(at, end).removeSuffix("\r")
        if (comment.any { it in lineBreaksForSome }) uncertain("a line comment must end with a plain line feed")
        out.append(' ')
        at = end
    }

    private fun blockComment() {
        val end = sql.indexOf("*/", at + 2)
        if (end < 0) uncertain("a comment is not closed")
        val body = sql.substring(at + 2, end)
        // Some engines nest comments and others do not, so an inner opening makes the end uncertain.
        if ("/*" in body || body.endsWith("/")) uncertain("nested comments are not accepted")
        if (body.startsWith("!") || body.startsWith("M!", ignoreCase = true)) conditional = true
        out.append(' ')
        at = end + 2
    }

    private fun string() {
        val prefix = tokens.lastOrNull()?.takeIf { it.piece == Piece.NAME && !it.quoted && out.endsWith(it.text) }
        if (prefix != null) {
            val word = prefix.text.lowercase()
            if (word in alternativeQuoting) uncertain("$word'…' strings are not accepted")
            if (word in rules.stringPrefixes) tokens.removeLast() else out.append(' ')
        }
        refuseUnicodeEscapes()
        val end = closing('\'', rules.backslashMayEscape)
        val body = sql.substring(at + 1, end)
        out.append('\'').append(if (body.all(::isPlain)) body else "x").append("' ")
        tokens += Token(Piece.OTHER, "'")
        at = end + 1
    }

    private fun quotedName(
        quote: Char,
        backslash: Boolean,
    ) {
        refuseUnicodeEscapes()
        val end = closing(quote, backslash)
        name(sql.substring(at + 1, end).replace("$quote$quote", "$quote"), end + 1)
    }

    private fun backtick() {
        if (!rules.backticks) uncertain("unexpected character `")
        quotedName('`', backslash = false)
    }

    private fun bracket() {
        when {
            rules.bracketNames -> {
                val doubled = rules.hashInNames
                var end = sql.indexOf(']', at)
                while (doubled && end >= 0 && sql.getOrNull(end + 1) == ']') end = sql.indexOf(']', end + 2)
                if (end < 0) uncertain("a quoted name is not closed")
                name(sql.substring(at + 1, end).replace("]]", "]"), end + 1)
            }

            else -> {
                symbol('[')
            }
        }
    }

    private fun name(
        text: String,
        next: Int,
    ) {
        if (text.isEmpty()) uncertain("a quoted name is empty")
        if (out.isNotEmpty() && (isNamePart(out.last()) || out.last() in "&\"")) out.append(' ')
        // The parser's own quoted names hold no quote, bracket or line break; the real name is kept in the token.
        out.append('"').append(if (text.any { it in unquotable }) "quoted" else text).append('"')
        if (sql.getOrNull(next)?.let(::isNamePart) == true) out.append(' ')
        tokens += Token(Piece.NAME, text, quoted = true)
        at = next
    }

    private fun number() {
        val literal = number.matchAt(sql, at)!!.value
        val glued = sql.getOrNull(at + literal.length)?.let(::isNamePart) == true
        when {
            !glued -> {
                tokens += Token(Piece.OTHER, literal)
                copy(literal.length)
            }

            rules.namesMayStartWithDigits -> {
                word()
            }

            else -> {
                uncertain("a number is glued to a word; separate them with a space")
            }
        }
    }

    private fun word() {
        val end = (at until sql.length).firstOrNull { !isNamePart(sql[it]) } ?: sql.length
        tokens += Token(Piece.NAME, sql.substring(at, end))
        copy(end - at)
    }

    /** A comment in MySQL, part of a name in SQL Server, an operator in PostgreSQL, and an error elsewhere. */
    private fun hash() {
        if (!rules.hashOperator) uncertain("'#' is not accepted; write comments as '-- '")
        out.append(' ')
        val operator = hashOperator.matchAt(sql, at)!!.value
        tokens += Token(Piece.SYMBOL, operator)
        copy(operator.length)
        out.append(' ')
    }

    private fun symbol(char: Char) {
        tokens += Token(Piece.SYMBOL, char.toString())
        copy(1)
    }

    /**
     * Where the piece that opens here closes. A doubled quote never closes it; if a backslash might escape a quote,
     * depending on the engine, a prefix or a setting, both readings must agree.
     */
    private fun closing(
        quote: Char,
        backslashMayEscape: Boolean,
    ): Int {
        val end = closing(quote, escapes = false, from = at + 1)
        if (end < 0) uncertain("a string or quoted name is not closed")
        if (backslashMayEscape && closing(quote, escapes = true, from = at + 1) != end) {
            uncertain("a backslash before a quote is ambiguous; double the quote ('') or use a bind parameter")
        }
        return end
    }

    private fun closing(
        quote: Char,
        escapes: Boolean,
        from: Int,
    ): Int {
        var index = from
        while (index < sql.length) {
            index +=
                when {
                    escapes && sql[index] == '\\' -> 2
                    sql[index] != quote -> 1
                    sql.getOrNull(index + 1) == quote -> 2
                    else -> return index
                }
        }
        return -1
    }

    /** `U&"…"` and `U&'…'` spell characters by number, so the name or text is not the one written. */
    private fun refuseUnicodeEscapes() {
        if (sql.getOrNull(at - 1) == '&' && sql.getOrNull(at - 2)?.lowercaseChar() == 'u') {
            uncertain("U& escapes are not accepted")
        }
    }

    private fun copy(length: Int) {
        out.append(sql, at, at + length)
        at += length
    }

    private fun isNameStart(char: Char) =
        char == '_' || char == '$' || (char in "@#" && rules.hashInNames) || isLetter(char)

    private fun isNamePart(char: Char) =
        char in '0'..'9' || char == '_' || char == '$' || (char in "@#" && rules.hashInNames) || isLetter(char)

    private fun isLetter(char: Char) = if (char.code <= ASCII) char.isLetter() else char.isLetterOrDigit()

    private fun isPlain(char: Char) = (char.code <= ASCII && char.isLetterOrDigit()) || char in " _.:,%+-"

    private fun Token.isSymbol(text: String) = piece == Piece.SYMBOL && this.text == text

    private fun Token.isWord(word: String) = piece == Piece.NAME && !quoted && text.equals(word, ignoreCase = true)

    private fun show(char: Char) = if (char in '!'..'~') char.toString() else "U+%04X".format(char.code)

    private fun uncertain(reason: String): Nothing = throw UncertainText(reason)

    private companion object {
        const val ASCII = 127
        val whitespace = setOf(' ', '\t', '\n', '\r')

        /** Characters that end a line comment for some engine or parser, and not for another. */
        val lineBreaksForSome = setOf('\r', '\u000B', '\u000C', '\u0085', ' ', ' ', '\u0000')
        val unquotable = setOf('"', '`', '[', ']', '\\', '\r', '\n')
        val alternativeQuoting = setOf("q", "nq")
        val dollarQuote = Regex("""\$(?:[\p{L}_][\p{L}\p{N}_]*)?\$""")
        val hashOperator = Regex("#[>#=-]*")
        val number =
            Regex("0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|[0-9][0-9_]*(?:\\.[0-9_]*)?(?:[eE][+-]?[0-9]+)?")

        /** Words of the grammar that no engine takes unquoted for a column. */
        val reserved =
            (
                "SELECT FROM WHERE AND OR NOT NULL AS CASE WHEN THEN ELSE END IN IS LIKE BETWEEN EXISTS UNION ALL " +
                    "DISTINCT ORDER BY GROUP HAVING JOIN ON LEFT RIGHT INNER OUTER CROSS FULL NATURAL USING CAST " +
                    "TRUE FALSE ASC DESC LIMIT OFFSET FETCH OVER PARTITION WITH INTERSECT EXCEPT VALUES EXPLAIN " +
                    "ANALYZE FOR GLOB"
            ).split(' ').toSet()

        /** Reserved words of Transact-SQL that start a statement: unquoted, none can be a name. */
        val verbs =
            setOf(
                "ALTER",
                "BACKUP",
                "BEGIN",
                "BULK",
                "CHECKPOINT",
                "COMMIT",
                "CREATE",
                "DBCC",
                "DECLARE",
                "DELETE",
                "DENY",
                "DROP",
                "EXEC",
                "EXECUTE",
                "GOTO",
                "GRANT",
                "IF",
                "INSERT",
                "KILL",
                "MERGE",
                "PRINT",
                "RAISERROR",
                "RECONFIGURE",
                "RESTORE",
                "RETURN",
                "REVERT",
                "REVOKE",
                "ROLLBACK",
                "SAVE",
                "SET",
                "SETUSER",
                "SHUTDOWN",
                "TRUNCATE",
                "UPDATE",
                "UPDATETEXT",
                "USE",
                "WAITFOR",
                "WHILE",
                "WRITETEXT",
                // Not reserved, yet they start statements that change something.
                "DISABLE",
                "ENABLE",
                "THROW",
                "SEND",
                "RECEIVE",
            )
    }
}
