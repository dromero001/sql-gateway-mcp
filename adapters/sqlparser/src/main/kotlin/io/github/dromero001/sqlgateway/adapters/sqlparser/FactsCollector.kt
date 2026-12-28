package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier.Companion.columnRef
import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier.Companion.unquote
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.TableRef
import net.sf.jsqlparser.expression.AnalyticExpression
import net.sf.jsqlparser.expression.Expression
import net.sf.jsqlparser.expression.Function
import net.sf.jsqlparser.expression.NextValExpression
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression
import net.sf.jsqlparser.schema.Column
import net.sf.jsqlparser.schema.Table
import net.sf.jsqlparser.statement.Statement
import net.sf.jsqlparser.statement.delete.Delete
import net.sf.jsqlparser.statement.insert.Insert
import net.sf.jsqlparser.statement.select.AllColumns
import net.sf.jsqlparser.statement.select.AllTableColumns
import net.sf.jsqlparser.statement.select.ForMode
import net.sf.jsqlparser.statement.select.FromItem
import net.sf.jsqlparser.statement.select.LateralSubSelect
import net.sf.jsqlparser.statement.select.ParenthesedFromItem
import net.sf.jsqlparser.statement.select.ParenthesedSelect
import net.sf.jsqlparser.statement.select.PlainSelect
import net.sf.jsqlparser.statement.select.Select
import net.sf.jsqlparser.statement.select.SelectItem
import net.sf.jsqlparser.statement.select.SetOperationList
import net.sf.jsqlparser.statement.select.TableFunction
import net.sf.jsqlparser.statement.select.TableStatement
import net.sf.jsqlparser.statement.select.WithItem
import net.sf.jsqlparser.statement.update.Update
import net.sf.jsqlparser.util.TablesNamesFinder
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Walks a whole statement (every subquery, CTE, join and expression) with JSqlParser's own complete traversal and
 * records the facts along the way. A visitor overrides one function per kind of node it cares about, hence their
 * number.
 */
@Suppress("TooManyFunctions")
internal class FactsCollector(
    private val rowFunctions: Boolean = false,
) : TablesNamesFinder<Any?>() {
    private val seenTables = mutableListOf<TableRef>()
    private val cteNames = mutableSetOf<String>()
    private val derivedNames = mutableSetOf<String>()
    private val columns = mutableSetOf<ColumnRef>()

    /** `*` and `t.*` where they feed another query or expression, not the output nor a count or an EXISTS. */
    private val stars = mutableSetOf<ColumnRef>()
    private val harmlessStars = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
    private var renamesByPosition = false
    val functions = mutableSetOf<String>()
    val aliases = mutableSetOf<String>()
    var combinesQueries = false
        private set
    var dataModifying = false
        private set
    var selectInto = false
        private set
    var locking = false
        private set
    var sequenceAccess = false
        private set

    /** Walks a statement whose own select list is [outputs]: a star there is an output, not a read. */
    fun collect(
        statement: Statement,
        outputs: List<SelectItem<*>>,
    ) {
        init(false)
        outputs.mapNotNullTo(harmlessStars) { it.expression }
        statement.accept(this, null)
    }

    fun collect(expression: Expression) {
        init(false)
        expression.accept(this, null)
    }

    /**
     * The columns read, plus what the walk alone does not see:
     * - the [names] of the text that it could not place, since the traversal skips some corners of the grammar;
     * - every `*` (as a column named `*`), when the columns behind it can be reached without naming them: through a
     *   list of names given by position, a set operation, or a whole row used as a value. Otherwise a column behind
     *   a star keeps its name, and is seen where it is used.
     */
    fun reads(
        names: Set<String>,
        everyStar: Boolean,
    ): Set<ColumnRef> {
        val placed =
            (
                columns.flatMap { listOf(it.name, it.qualifier) } + functions.map { it.substringAfterLast('.') } +
                    functions + aliases + cteNames + derivedNames +
                    seenTables.flatMap { listOf(it.schema, it.name, it.alias) }
            ).mapNotNullTo(mutableSetOf()) { it?.lowercase() }
        val wholeRows = columns.any { it.qualifier == null && it.name.lowercase() in cteNames + derivedNames }
        val reachable = everyStar || renamesByPosition || combinesQueries || wholeRows
        return columns + names.filter { it.lowercase() !in placed }.map { ColumnRef(null, it) } +
            if (wholeRows) {
                stars + ANY_COLUMN
            } else if (reachable) {
                stars
            } else {
                emptySet()
            }
    }

    /** PostgreSQL reads `c.to_json` as `to_json(c)` when c has no such column: the whole row, not one column. */
    fun isRowFunction(column: Column): Boolean =
        rowFunctions && column.table != null && unquote(column.columnName)?.lowercase() in rowFunctionNames

    /** The base tables read, in order of appearance, without the names of CTEs. */
    fun tables(): List<TableRef> =
        seenTables.filter { it.schema != null || it.name.lowercase() !in cteNames }.distinct()

    fun isBaseTable(item: FromItem): Boolean =
        item is Table && item.alias?.aliasColumns.isNullOrEmpty() &&
            (item.schemaName != null || unquote(item.name)?.lowercase() !in cteNames)

    override fun <S> visit(
        withItem: WithItem<*>,
        context: S,
    ): Any? {
        withItem.aliasName?.let { cteNames += unquote(it)!!.lowercase() }
        withItem.withItemList?.forEach { item -> unquote(item.toString())?.let { aliases += it } }
        if (!withItem.withItemList.isNullOrEmpty()) renamesByPosition = true
        if (withItem.parenthesedStatement != null && withItem.parenthesedStatement !is ParenthesedSelect) {
            dataModifying = true
        }
        return super.visit(withItem, context)
    }

    override fun <S> visit(
        table: Table,
        context: S,
    ): Any? {
        unquote(table.name)?.let { name ->
            seenTables += TableRef(unquote(table.schemaName), name, table.alias?.name?.let(::unquote))
        }
        if (!table.alias?.aliasColumns.isNullOrEmpty()) {
            addAliasColumns(table.alias)
        }
        return super.visit(table, context)
    }

    override fun <S> visit(
        tableColumn: Column,
        context: S,
    ): Any? {
        if (tableColumn.columnName != null) columns += columnRef(tableColumn)
        if (isRowFunction(tableColumn)) columns += ColumnRef(unquote(tableColumn.table?.name), ANY_COLUMN.name)
        return super.visit(tableColumn, context)
    }

    override fun <S> visit(
        allColumns: AllColumns,
        context: S,
    ): Any? {
        if (allColumns !in harmlessStars) stars += ANY_COLUMN
        return super.visit(allColumns, context)
    }

    override fun <S> visit(
        allTableColumns: AllTableColumns,
        context: S,
    ): Any? {
        if (allTableColumns !in harmlessStars) {
            stars += ColumnRef(unquote(allTableColumns.table?.name), ANY_COLUMN.name)
        }
        return super.visit(allTableColumns, context)
    }

    override fun <S> visit(
        exists: ExistsExpression,
        context: S,
    ): Any? {
        val query = (exists.rightExpression as? ParenthesedSelect)?.select as? PlainSelect
        query?.selectItems?.mapNotNullTo(harmlessStars) { it.expression }
        return super.visit(exists, context)
    }

    override fun <S> visit(
        table: TableStatement,
        context: S,
    ): Any? {
        stars += ANY_COLUMN
        return super.visit(table, context)
    }

    override fun <S> visit(
        function: Function,
        context: S,
    ): Any? {
        function.name?.let { functions += unquotedName(it) }
        val parameters = function.parameters.orEmpty()
        when {
            function.name.equals("count", ignoreCase = true) -> parameters.filterTo(harmlessStars) { it is AllColumns }

            // A row passed to a function comes back whole, whatever its columns are called.
            parameters.any { it is AllColumns } -> columns += ANY_COLUMN
        }
        return super.visit(function, context)
    }

    override fun <S> visit(
        analytic: AnalyticExpression,
        context: S,
    ): Any? {
        analytic.name?.let { functions += unquotedName(it) }
        return super.visit(analytic, context)
    }

    override fun <S> visit(
        tableFunction: TableFunction,
        context: S,
    ): Any? {
        addAliasColumns(tableFunction.alias)
        return super.visit(tableFunction, context)
    }

    override fun <S> visit(
        nextVal: NextValExpression,
        context: S,
    ): Any? {
        sequenceAccess = true
        return super.visit(nextVal, context)
    }

    override fun <S> visit(
        item: SelectItem<*>,
        context: S,
    ): Any? {
        item.alias
            ?.name
            ?.let(::unquote)
            ?.let { aliases += it }
        return super.visit(item, context)
    }

    override fun <S> visit(
        plainSelect: PlainSelect,
        context: S,
    ): Any? {
        if (!plainSelect.intoTables.isNullOrEmpty() ||
            plainSelect.mySqlSelectIntoClause != null ||
            plainSelect.intoTempTable != null
        ) {
            selectInto = true
        }
        checkLocking(plainSelect)
        return super.visit(plainSelect, context)
    }

    override fun <S> visit(
        select: ParenthesedSelect,
        context: S,
    ): Any? {
        select.alias
            ?.name
            ?.let(::unquote)
            ?.let { derivedNames += it.lowercase() }
        addAliasColumns(select.alias)
        checkLocking(select)
        return super.visit(select, context)
    }

    override fun <S> visit(
        item: ParenthesedFromItem,
        context: S,
    ): Any? {
        addAliasColumns(item.alias)
        return super.visit(item, context)
    }

    override fun <S> visit(
        lateralSubSelect: LateralSubSelect,
        context: S,
    ): Any? {
        addAliasColumns(lateralSubSelect.alias)
        return super.visit(lateralSubSelect, context)
    }

    override fun <S> visit(
        list: SetOperationList,
        context: S,
    ): Any? {
        checkLocking(list)
        combinesQueries = true
        return super.visit(list, context)
    }

    override fun <S> visit(
        delete: Delete,
        context: S,
    ): Any? {
        dataModifying = true
        return super.visit(delete, context)
    }

    override fun <S> visit(
        update: Update,
        context: S,
    ): Any? {
        dataModifying = true
        return super.visit(update, context)
    }

    override fun <S> visit(
        insert: Insert,
        context: S,
    ): Any? {
        dataModifying = true
        return super.visit(insert, context)
    }

    private fun checkLocking(select: Select) {
        val lockingMode = select.forMode != null && select.forMode !in harmlessModes
        if (lockingMode || select.forUpdateTable != null) locking = true
    }

    private fun addAliasColumns(alias: net.sf.jsqlparser.expression.Alias?) {
        if (!alias?.aliasColumns.isNullOrEmpty()) {
            renamesByPosition = true
            stars += ANY_COLUMN
        }
        alias?.aliasColumns?.forEach { column -> unquote(column.name)?.let { aliases += it } }
    }

    private fun unquotedName(name: String) = name.split('.').joinToString(".") { unquote(it) ?: it }

    private companion object {
        /** A whole row: every column of the tables it comes from. */
        val ANY_COLUMN = ColumnRef(null, "*")

        /** Built-in functions of PostgreSQL that take a row of any table and return its values. */
        val rowFunctionNames =
            setOf("to_json", "to_jsonb", "row_to_json", "json_agg", "jsonb_agg", "array_agg", "record_out", "text") +
                setOf(
                    "record_send",
                    "json_strip_nulls",
                    "concat",
                    "format",
                    "quote_literal",
                    "quote_nullable",
                    "hstore",
                )

        /** DB2's FOR READ ONLY and FOR FETCH ONLY take no lock. */
        val harmlessModes = setOf(ForMode.READ_ONLY, ForMode.FETCH_ONLY)
    }
}
