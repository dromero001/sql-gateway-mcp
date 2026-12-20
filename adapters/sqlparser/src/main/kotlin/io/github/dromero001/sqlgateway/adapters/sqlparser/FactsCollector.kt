package io.github.dromero001.sqlgateway.adapters.sqlparser

import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier.Companion.columnRef
import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier.Companion.unquote
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.TableRef
import net.sf.jsqlparser.expression.AnalyticExpression
import net.sf.jsqlparser.expression.Expression
import net.sf.jsqlparser.expression.Function
import net.sf.jsqlparser.expression.NextValExpression
import net.sf.jsqlparser.schema.Column
import net.sf.jsqlparser.schema.Table
import net.sf.jsqlparser.statement.Statement
import net.sf.jsqlparser.statement.delete.Delete
import net.sf.jsqlparser.statement.insert.Insert
import net.sf.jsqlparser.statement.select.ForMode
import net.sf.jsqlparser.statement.select.FromItem
import net.sf.jsqlparser.statement.select.LateralSubSelect
import net.sf.jsqlparser.statement.select.ParenthesedSelect
import net.sf.jsqlparser.statement.select.PlainSelect
import net.sf.jsqlparser.statement.select.Select
import net.sf.jsqlparser.statement.select.SelectItem
import net.sf.jsqlparser.statement.select.SetOperationList
import net.sf.jsqlparser.statement.select.TableFunction
import net.sf.jsqlparser.statement.select.WithItem
import net.sf.jsqlparser.statement.update.Update
import net.sf.jsqlparser.util.TablesNamesFinder

/**
 * Walks a whole statement (every subquery, CTE, join and expression) with JSqlParser's own complete traversal and
 * records the facts along the way. A visitor overrides one function per kind of node it cares about, hence their
 * number.
 */
@Suppress("TooManyFunctions")
internal class FactsCollector : TablesNamesFinder<Any?>() {
    private val seenTables = mutableListOf<TableRef>()
    private val cteNames = mutableSetOf<String>()
    val columns = mutableSetOf<ColumnRef>()
    val functions = mutableSetOf<String>()
    val aliases = mutableSetOf<String>()
    var dataModifying = false
        private set
    var selectInto = false
        private set
    var locking = false
        private set
    var sequenceAccess = false
        private set

    fun collect(statement: Statement) {
        init(false)
        statement.accept(this, null)
    }

    fun collect(expression: Expression) {
        init(false)
        expression.accept(this, null)
    }

    /** The base tables read, in order of appearance, without the names of CTEs. */
    fun tables(): List<TableRef> =
        seenTables.filter { it.schema != null || it.name.lowercase() !in cteNames }.distinct()

    fun isBaseTable(item: FromItem): Boolean =
        item is Table && (item.schemaName != null || unquote(item.name)?.lowercase() !in cteNames)

    override fun <S> visit(
        withItem: WithItem<*>,
        context: S,
    ): Any? {
        withItem.aliasName?.let { cteNames += unquote(it)!!.lowercase() }
        withItem.withItemList?.forEach { item -> unquote(item.toString())?.let { aliases += it } }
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
        return super.visit(table, context)
    }

    override fun <S> visit(
        tableColumn: Column,
        context: S,
    ): Any? {
        if (tableColumn.columnName != null) columns += columnRef(tableColumn)
        return super.visit(tableColumn, context)
    }

    override fun <S> visit(
        function: Function,
        context: S,
    ): Any? {
        function.name?.let { functions += unquotedName(it) }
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
        addAliasColumns(select.alias)
        checkLocking(select)
        return super.visit(select, context)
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
        alias?.aliasColumns?.forEach { column -> unquote(column.name)?.let { aliases += it } }
    }

    private fun unquotedName(name: String) = name.split('.').joinToString(".") { unquote(it) ?: it }

    private companion object {
        /** DB2's FOR READ ONLY and FOR FETCH ONLY take no lock. */
        val harmlessModes = setOf(ForMode.READ_ONLY, ForMode.FETCH_ONLY)
    }
}
