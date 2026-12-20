package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.domain.Engine
import net.sf.jsqlparser.parser.CCJSqlParserConstants.EOF
import net.sf.jsqlparser.parser.CCJSqlParserConstants.K_LIKE
import net.sf.jsqlparser.parser.CCJSqlParserConstants.K_SAMPLE
import net.sf.jsqlparser.parser.CCJSqlParserConstants.S_IDENTIFIER
import net.sf.jsqlparser.parser.CCJSqlParserConstants.S_QUOTED_IDENTIFIER
import net.sf.jsqlparser.parser.CCJSqlParserUtil
import net.sf.jsqlparser.parser.Token
import net.sf.jsqlparser.parser.TokenMgrException

/**
 * Valid SQL that JSqlParser cannot parse, rewritten so that it can, for the classifier's eyes only: the engine still
 * runs the text it was given, and the rewritten text goes through the whole policy like any other.
 *
 * The gaps are found with the parser's own lexer, so a word inside a string, a comment or a quoted name is never
 * touched, and the rewrite is used only when lexing it again gives the same tokens with just the bridged ones
 * changed; anything else is left unparseable, and so refused.
 *
 * - `sample` is a keyword of JSqlParser only (for the SAMPLE clause of Oracle), a plain name in every
 *   engine the gateway knows: it is quoted, in its own case, which is how the parser would report the bare name.
 * - `GLOB` is SQLite's case-sensitive `LIKE` with wildcards, a binary operator that JSqlParser lacks: in SQLite only,
 *   it is read as `LIKE`, which has the same operands, so the same tables, columns and functions. A name `glob` the
 *   rewrite would turn into `LIKE` leaves the statement unparseable, so a name is never taken for the operator.
 */
internal object ParserGaps {
    /** The text with its gaps bridged, or null when it has none or the rewrite would not be local. */
    fun bridge(
        sql: String,
        engine: Engine,
    ): String? {
        val tokens = tokens(sql, engine) ?: return null
        val replacements = tokens.mapNotNull { token -> replacementOf(token, engine)?.let { token to it } }.toMap()
        if (replacements.isEmpty()) return null
        val rewritten = rewrite(sql, replacements) ?: return null
        val expected = tokens.map { replacements[it] ?: Lexeme(it.kind, it.image) }
        return rewritten.takeIf { tokens(it, engine)?.map { token -> Lexeme(token.kind, token.image) } == expected }
    }

    private data class Lexeme(
        val kind: Int,
        val image: String,
    )

    private fun replacementOf(
        token: Token,
        engine: Engine,
    ): Lexeme? =
        when {
            token.kind == K_SAMPLE -> {
                Lexeme(S_QUOTED_IDENTIFIER, "\"${token.image}\"")
            }

            engine == Engine.SQLITE && token.kind == S_IDENTIFIER && token.image.equals("glob", ignoreCase = true) -> {
                Lexeme(K_LIKE, "LIKE")
            }

            else -> {
                null
            }
        }

    private fun rewrite(
        sql: String,
        replacements: Map<Token, Lexeme>,
    ): String? {
        val text = StringBuilder()
        var copied = 0
        for ((token, lexeme) in replacements.entries.sortedBy { it.key.absoluteBegin }) {
            val start = token.absoluteBegin - 1
            if (start < copied || !sql.regionMatches(start, token.image, 0, token.image.length)) return null
            text.append(sql, copied, start).append(lexeme.image)
            copied = start + token.image.length
        }
        return text.append(sql, copied, sql.length).toString()
    }

    private fun tokens(
        sql: String,
        engine: Engine,
    ): List<Token>? =
        try {
            val parser = CCJSqlParserUtil.newParser(sql).withSquareBracketQuotation(engine == Engine.SQLSERVER)
            generateSequence { parser.nextToken }.takeWhile { it.kind != EOF }.toList()
        } catch (_: TokenMgrException) {
            null
        }
}
