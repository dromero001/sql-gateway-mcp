package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.domain.Engine

/** A statement cut into pieces by its own engine's rules, or the reason why its engine's reading is not certain. */
internal sealed interface SqlText {
    data class Refused(
        val reason: String,
    ) : SqlText

    /**
     * The statement [rewritten] so that a parser with other quoting rules cannot cut it elsewhere: comments become a
     * space, strings plain ones and quoted names `"names"`. What the parser may miss is reported from the pieces:
     * [names] is every name outside strings and comments that is not a reserved word, [calls] the ones followed by a
     * parenthesis.
     */
    data class Read(
        val rewritten: String,
        val names: Set<String>,
        val calls: Set<String>,
        /** An unquoted word that starts another statement in Transact-SQL, which needs no semicolon between them. */
        val strayVerb: String?,
        /** `sequence.NEXTVAL`, which Oracle, DB2 and H2 read as a call although it looks like a column. */
        val nextValue: Boolean,
        /** `FOR JSON` or `FOR XML`: SQL Server returns every row as one document, whatever the select list says. */
        val rowsAsDocument: Boolean,
        /** `TABLE t`, short for `SELECT * FROM t`, which the parser takes for a table called TABLE. */
        val tableCommand: Boolean,
        val conditionalComment: Boolean,
        val ambiguousDashes: Boolean,
    ) : SqlText

    companion object {
        fun read(
            sql: String,
            engine: Engine,
        ): SqlText =
            try {
                SqlLexer(sql, Quoting.of(engine)).run()
            } catch (uncertain: UncertainText) {
                Refused(uncertain.reason)
            }
    }
}

/** Thrown inside the lexer when a piece could be read in two ways; it becomes [SqlText.Refused]. */
internal class UncertainText(
    val reason: String,
) : Exception(reason) {
    override fun fillInStackTrace(): Throwable = this
}

/** The lexical rules in which the engines differ. */
internal data class Quoting(
    val engine: Engine,
) {
    /** Whether a backslash may escape a quote: always, by a prefix (E'…') or by a server setting. */
    val backslashMayEscape = engine in setOf(Engine.MYSQL, Engine.MARIADB, Engine.POSTGRESQL, Engine.GENERIC)
    val mysqlComments = engine in setOf(Engine.MYSQL, Engine.MARIADB, Engine.GENERIC)
    val backticks = engine !in setOf(Engine.POSTGRESQL, Engine.SQLSERVER)
    val bracketNames = engine in setOf(Engine.SQLSERVER, Engine.SQLITE)
    val hashInNames = engine == Engine.SQLSERVER
    val hashOperator = engine == Engine.POSTGRESQL
    val namesMayStartWithDigits = engine in setOf(Engine.MYSQL, Engine.MARIADB)
    val statementsWithoutSemicolon = engine == Engine.SQLSERVER
    val nextValueAsColumn = engine in setOf(Engine.H2, Engine.GENERIC)

    /** The letters that change the meaning of the string they are glued to; any other word is a separate piece. */
    val stringPrefixes: Set<String> =
        when (engine) {
            Engine.POSTGRESQL, Engine.GENERIC -> setOf("e", "n", "b", "x")
            Engine.MYSQL, Engine.MARIADB -> setOf("n", "b", "x")
            Engine.SQLSERVER -> setOf("n")
            Engine.SQLITE -> setOf("x")
            Engine.H2 -> setOf("n", "x")
        }

    companion object {
        fun of(engine: Engine) = Quoting(engine)
    }
}
