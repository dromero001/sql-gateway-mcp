package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.application.port.SqlClassifier
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.OutputItem
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import net.sf.jsqlparser.JSQLParserException
import net.sf.jsqlparser.expression.Expression
import net.sf.jsqlparser.parser.CCJSqlParserUtil
import net.sf.jsqlparser.schema.Column
import net.sf.jsqlparser.schema.Table
import net.sf.jsqlparser.statement.ExplainStatement
import net.sf.jsqlparser.statement.Statement
import net.sf.jsqlparser.statement.select.AllColumns
import net.sf.jsqlparser.statement.select.AllTableColumns
import net.sf.jsqlparser.statement.select.FromItem
import net.sf.jsqlparser.statement.select.ParenthesedSelect
import net.sf.jsqlparser.statement.select.PlainSelect
import net.sf.jsqlparser.statement.select.Select
import net.sf.jsqlparser.statement.select.SelectItem
import net.sf.jsqlparser.statement.select.SetOperationList

/**
 * The [SqlClassifier] over JSqlParser: it parses the text, counts the statements, names the kind of the first one
 * and, for a query, walks it to report the facts the domain's QueryPolicy and MaskingPolicy need. It never decides;
 * unparseable SQL is reported as such, never passed through.
 */
class JSqlParserClassifier : SqlClassifier {
    override fun classify(
        sql: String,
        engine: Engine,
    ): Classification {
        val statements =
            try {
                parse(sql, engine)
            } catch (exception: JSQLParserException) {
                // Only text that does not parse is bridged (ParserGaps); what it gives is judged like any other.
                ParserGaps.bridge(sql, engine)?.let { parseOrNull(it, engine) }
                    ?: return Classification.Unparseable(shortReason(exception))
            }
        if (statements.isNullOrEmpty()) return Classification.Unparseable("no statement found")
        val comments = Comments.scan(sql, mysqlFamily = engine in mysqlComments)
        val first = statements.first()
        val kind = kindOf(first)
        val facts =
            if (statements.size == 1 && kind != null && kind !is StatementKind.Other) {
                describe(first, kind)
            } else {
                StatementFacts(kind = kind ?: StatementKind.Other("unknown"), statementCount = statements.size)
            }
        return Classification.Parsed(
            facts.copy(conditionalComment = comments.conditional, ambiguousComment = comments.ambiguousDashes),
        )
    }

    private fun parse(
        sql: String,
        engine: Engine,
    ): List<Statement>? =
        CCJSqlParserUtil.parseStatements(sql) { parser ->
            parser.withSquareBracketQuotation(engine == Engine.SQLSERVER).withTimeOut(PARSE_TIMEOUT_MS)
        }

    private fun parseOrNull(
        sql: String,
        engine: Engine,
    ): List<Statement>? =
        try {
            parse(sql, engine)
        } catch (_: JSQLParserException) {
            null
        }

    private fun kindOf(statement: Statement): StatementKind? =
        when {
            statement is Select -> {
                StatementKind.Query
            }

            statement is ExplainStatement && statement.statement is Select -> {
                StatementKind.ExplainOfQuery
            }

            statement is ExplainStatement -> {
                StatementKind.Other(
                    "EXPLAIN ${statement.statement?.let(::nameOf).orEmpty()}".trim(),
                )
            }

            else -> {
                StatementKind.Other(nameOf(statement))
            }
        }

    private fun describe(
        statement: Statement,
        kind: StatementKind,
    ): StatementFacts {
        val collector = FactsCollector()
        collector.collect(statement)
        val query = (if (statement is ExplainStatement) null else statement as? Select)?.let(::unwrap)
        val plain = query as? PlainSelect
        return StatementFacts(
            kind = kind,
            tables = collector.tables(),
            columns = collector.columns,
            functions = collector.functions,
            outputs = plain?.selectItems?.map(::outputOf),
            derivedSources = plain != null && fromItemsOf(plain).any { !collector.isBaseTable(it) },
            aliases = collector.aliases,
            combinesQueries = query is SetOperationList,
            dataModifyingCte = collector.dataModifying,
            selectInto = collector.selectInto,
            lockingClause = collector.locking,
            sequenceAccess = collector.sequenceAccess,
        )
    }

    private fun unwrap(select: Select): Select =
        if (select is ParenthesedSelect && select.select != null) unwrap(select.select) else select

    private fun fromItemsOf(plain: PlainSelect): List<FromItem> =
        listOfNotNull(plain.fromItem) + plain.joins.orEmpty().mapNotNull { it.fromItem }

    private fun outputOf(item: SelectItem<*>): OutputItem =
        when (val expression: Expression? = item.expression) {
            is AllTableColumns -> OutputItem.Star(unquote(expression.table?.name))
            is AllColumns -> OutputItem.Star(null)
            is Column -> OutputItem.Column(columnRef(expression))
            null -> OutputItem.Expression(emptySet())
            else -> OutputItem.Expression(FactsCollector().also { it.collect(expression) }.columns)
        }

    private fun nameOf(statement: Statement): String =
        statement.javaClass.simpleName
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .uppercase()

    private fun shortReason(exception: JSQLParserException): String {
        val text = (exception.cause?.message ?: exception.message).orEmpty()
        val firstLine =
            text
                .lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
        return firstLine.take(MAX_REASON_CHARS).ifEmpty { "syntax error" }
    }

    internal companion object {
        private const val PARSE_TIMEOUT_MS = 5_000L
        private const val MAX_REASON_CHARS = 160
        private val mysqlComments = setOf(Engine.MYSQL, Engine.MARIADB, Engine.GENERIC)

        fun columnRef(column: Column) = ColumnRef(unquote(column.table?.name), unquote(column.columnName)!!)

        fun unquote(name: String?): String? {
            if (name.isNullOrEmpty()) return null
            val quoted =
                name.length >= 2 &&
                    (
                        (name.first() == '"' && name.last() == '"') ||
                            (name.first() == '`' && name.last() == '`') ||
                            (name.first() == '[' && name.last() == ']')
                    )
            return if (quoted) name.substring(1, name.length - 1) else name
        }

        fun tableName(table: Table) = unquote(table.name)
    }
}
