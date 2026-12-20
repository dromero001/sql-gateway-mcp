package io.github.dromero001.sqlgateway.domain

/** A masking rule of a connection: columns matching [pattern] are shown through [mask]. */
data class MaskingRule(
    val pattern: ColumnPattern,
    val mask: Mask,
)

/** An output column as the JDBC driver reports it: its label, and its source when the driver knows it. */
data class ReportedColumn(
    val label: String,
    val schema: String?,
    val table: String?,
    val column: String?,
)

/**
 * Decides which output columns of a query to mask (ADR 4). A column is masked when:
 * - the source the driver reports matches a rule, or, when it reports no table, its label names a masked column of
 *   a table the statement reads; or
 * - the statement reads a masked column and the column may come from it: through the select list when the output
 *   positions are known (a renamed column, an expression over it), otherwise every column the driver does not vouch
 *   for as a plain, unmasked base column.
 *
 * Drivers disagree on what they report (some give the alias as the column name, some give no table for an
 * expression), so the select list as parsed is trusted over the driver, and doubt resolves to masking.
 */
class MaskingPolicy(
    private val rules: List<MaskingRule>,
) {
    fun decide(
        facts: StatementFacts,
        reported: List<ReportedColumn>,
    ): List<Mask?> {
        if (rules.isEmpty()) return reported.map { null }
        val readMasks = facts.columns.mapNotNull { maskOf(it, facts.tables) }
        val positions = if (facts.derivedSources) null else positionsOf(facts.outputs, reported.size)
        return reported.mapIndexed { index, column ->
            (maskOfSource(column) ?: maskOfUnreported(column, facts)) ?: when {
                readMasks.isEmpty() -> {
                    null
                }

                else -> {
                    when (val item = positions?.get(index)) {
                        is OutputItem.Column -> maskOf(item.ref, facts.tables)
                        is OutputItem.Expression -> Mask.strongest(item.reads.mapNotNull { maskOf(it, facts.tables) })
                        is OutputItem.Star, null -> fallback(column, facts, readMasks)
                    }
                }
            }
        }
    }

    private fun maskOfSource(column: ReportedColumn): Mask? =
        if (column.table.isNullOrBlank() || column.column.isNullOrBlank()) {
            null
        } else {
            Mask.strongest(
                rules.filter { it.pattern.matches(column.schema, column.table, column.column) }.map { it.mask },
            )
        }

    /** When the driver reports no table (SQL Server, for one), the label is taken as a column of any table read. */
    private fun maskOfUnreported(
        column: ReportedColumn,
        facts: StatementFacts,
    ): Mask? =
        if (column.table.isNullOrBlank()) maskOf(ColumnRef(null, column.column ?: column.label), facts.tables) else null

    /** The mask of a column reference, resolved against the tables of the statement; unresolvable means any. */
    private fun maskOf(
        ref: ColumnRef,
        tables: List<TableRef>,
    ): Mask? {
        val qualified =
            ref.qualifier?.let { qualifier ->
                tables.filter {
                    qualifier.equals(it.alias, ignoreCase = true) || qualifier.equals(it.name, ignoreCase = true)
                }
            }
        val candidates = qualified?.ifEmpty { null } ?: tables
        val masks =
            if (candidates.isEmpty()) {
                rules.filter { it.pattern.matches(null, null, ref.name) }.map { it.mask }
            } else {
                candidates.flatMap { table ->
                    rules.filter { it.pattern.matches(table.schema, table.name, ref.name) }.map { it.mask }
                }
            }
        return Mask.strongest(masks)
    }

    /** Lines the select list up with the reported columns; null when they cannot be lined up with certainty. */
    private fun positionsOf(
        outputs: List<OutputItem>?,
        count: Int,
    ): List<OutputItem>? {
        if (outputs == null) return null
        val stars = outputs.count { it is OutputItem.Star }
        return when {
            stars == 0 -> {
                outputs.takeIf { it.size == count }
            }

            stars > 1 -> {
                null
            }

            else -> {
                val width = count - (outputs.size - 1)
                if (width <
                    0
                ) {
                    null
                } else {
                    outputs.flatMap { item -> List(if (item is OutputItem.Star) width else 1) { item } }
                }
            }
        }
    }

    private fun fallback(
        column: ReportedColumn,
        facts: StatementFacts,
        readMasks: List<Mask>,
    ): Mask? {
        val plainBaseColumn =
            !facts.combinesQueries &&
                !column.table.isNullOrBlank() &&
                !column.column.isNullOrBlank() &&
                column.column.equals(column.label, ignoreCase = true) &&
                facts.aliases.none { it.equals(column.label, ignoreCase = true) } &&
                facts.tables.any { it.name.equals(column.table, ignoreCase = true) }
        return if (plainBaseColumn) null else Mask.strongest(readMasks)
    }
}
