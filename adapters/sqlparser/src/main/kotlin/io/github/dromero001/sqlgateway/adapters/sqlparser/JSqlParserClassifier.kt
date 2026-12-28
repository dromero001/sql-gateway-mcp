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

/**
 * The [SqlClassifier] over JSqlParser: it parses the text, counts the statements, names the kind of the first one
 * and, for a query, walks it to report the facts the domain's QueryPolicy and MaskingPolicy need. It never decides;
 * unparseable SQL is reported as such, never passed through.
 */
class JSqlParserClassifier : SqlClassifier {
    override fun classify(
        sql: String,
        engine: Engine,
    ): Classification =
        when (val text = SqlText.read(sql, engine)) {
            is SqlText.Refused -> Classification.Unparseable(text.reason)
            is SqlText.Read -> classifyOrRefuse(text, engine)
        }

    private fun classifyOrRefuse(
        text: SqlText.Read,
        engine: Engine,
    ): Classification =
        try {
            classify(text, engine)
        } catch (_: StackOverflowError) {
            Classification.Unparseable("the statement is nested too deeply")
        }

    /** The parser only ever sees the text as its engine reads it ([SqlText]), never the text as sent. */
    private fun classify(
        text: SqlText.Read,
        engine: Engine,
    ): Classification {
        val statements =
            try {
                parse(text.rewritten)
            } catch (exception: JSQLParserException) {
                // Only text that does not parse is bridged (ParserGaps); what it gives is judged like any other.
                ParserGaps.bridge(text.rewritten, engine)?.let(::parseOrNull)
                    ?: return Classification.Unparseable(shortReason(exception))
            }
        if (statements.isNullOrEmpty()) return Classification.Unparseable("no statement found")
        val first = statements.first()
        val kind = kindOf(first)
        if (text.tableCommand && statements.size == 1 && kind is StatementKind.Query) {
            return Classification.Unparseable("write SELECT * FROM t instead of TABLE t")
        }
        val facts =
            if (statements.size == 1 && kind != null && kind !is StatementKind.Other) {
                describe(first, kind, text, engine)
            } else {
                StatementFacts(kind = kind ?: StatementKind.Other("unknown"), statementCount = statements.size)
            }
        return Classification.Parsed(
            facts.copy(
                functions = facts.functions + text.calls,
                sequenceAccess = facts.sequenceAccess || text.nextValue,
                conditionalComment = text.conditionalComment,
                ambiguousComment = text.ambiguousDashes,
                strayVerb = text.strayVerb,
            ),
        )
    }

    private fun parse(sql: String): List<Statement>? =
        CCJSqlParserUtil.parseStatements(sql) { parser ->
            parser.withSquareBracketQuotation(false).withTimeOut(PARSE_TIMEOUT_MS)
        }

    private fun parseOrNull(sql: String): List<Statement>? =
        try {
            parse(sql)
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
        text: SqlText.Read,
        engine: Engine,
    ): StatementFacts {
        val query = (if (statement is ExplainStatement) null else statement as? Select)?.let(::unwrap)
        // FOR JSON and FOR XML turn the rows into one document, so no output column is an item of the select list.
        val plain = (query as? PlainSelect)?.takeUnless { text.rowsAsDocument }
        val collector = FactsCollector(rowFunctions = engine in rowFunctionEngines)
        collector.collect(statement, outputs = plain?.selectItems.orEmpty())
        return StatementFacts(
            kind = kind,
            tables = collector.tables(),
            columns = collector.reads(text.names, everyStar = text.rowsAsDocument),
            functions = collector.functions,
            outputs = plain?.selectItems?.map { outputOf(it, engine) },
            derivedSources =
                text.rowsAsDocument ||
                    (plain != null && fromItemsOf(plain).any { !collector.isBaseTable(it) }),
            aliases = collector.aliases,
            combinesQueries = collector.combinesQueries,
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

    private fun outputOf(
        item: SelectItem<*>,
        engine: Engine,
    ): OutputItem {
        val expression: Expression? = item.expression
        val collector = FactsCollector(rowFunctions = engine in rowFunctionEngines)
        return when {
            expression is AllTableColumns -> {
                OutputItem.Star(unquote(expression.table?.name))
            }

            expression is AllColumns -> {
                OutputItem.Star(null)
            }

            expression is Column && !collector.isRowFunction(expression) -> {
                OutputItem.Column(columnRef(expression))
            }

            expression == null -> {
                OutputItem.Expression(emptySet())
            }

            else -> {
                collector.collect(expression)
                val text = SqlText.read(expression.toString(), engine) as? SqlText.Read
                OutputItem.Expression(collector.reads(text?.names.orEmpty(), everyStar = true))
            }
        }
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

        /** Engines where `c.f` may call the function f with the whole row c. */
        private val rowFunctionEngines = setOf(Engine.POSTGRESQL, Engine.GENERIC)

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
