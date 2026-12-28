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
 *
 * A rule's own mask (a hash, the last characters) is only for the column itself. Anything computed from it, or whose
 * origin is in doubt, is redacted: a query could otherwise ask for the value piece by piece.
 */
class MaskingPolicy(
    private val rules: List<MaskingRule>,
) {
    /** Whether the statement reads a masked column anywhere, so that even an error message could quote its values. */
    fun readsMasked(facts: StatementFacts): Boolean = facts.columns.any { maskOf(it, facts.tables) != null }

    fun decide(
        facts: StatementFacts,
        reported: List<ReportedColumn>,
    ): List<Mask?> {
        if (rules.isEmpty()) return reported.map { null }
        val doubt = if (readsMasked(facts)) Mask.Redact else null
        val positions = if (facts.derivedSources) null else positionsOf(facts.outputs, reported.size)
        return reported.mapIndexed { index, column ->
            val source = maskOfSource(column)
            val item = positions?.get(index)
            if (source != null && !facts.combinesQueries && item !is OutputItem.Expression) {
                source
            } else {
                val origin =
                    when (item) {
                        is OutputItem.Column -> maskOfColumn(item.ref, facts.tables)
                        is OutputItem.Expression -> redactIf(item.reads.any { maskOf(it, facts.tables) != null })
                        is OutputItem.Star -> null
                        null -> if (isPlainBaseColumn(column, facts)) null else doubt
                    }
                Mask.strongest(listOfNotNull(source, maskOfUnreported(column, facts), origin))
            }
        }
    }

    private fun redactIf(condition: Boolean) = if (condition) Mask.Redact else null

    /** A column in the select list; the name of a table there is its whole row as one value. */
    private fun maskOfColumn(
        ref: ColumnRef,
        tables: List<TableRef>,
    ): Mask? = if (wholeRowOf(ref, tables).isEmpty()) maskOf(ref, tables) else redactIf(maskOf(ref, tables) != null)

    private fun wholeRowOf(
        ref: ColumnRef,
        tables: List<TableRef>,
    ) = tables.filter { ref.qualifier == null && it.isCalled(ref.name) }

    private fun TableRef.isCalled(text: String) =
        text.equals(alias, ignoreCase = true) || text.equals(name, ignoreCase = true)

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
        val column = ref.name.takeUnless { it == "*" }
        val qualified = ref.qualifier?.let { qualifier -> tables.filter { it.isCalled(qualifier) } }
        val candidates =
            (qualified?.ifEmpty { null } ?: tables).map { it to column } + wholeRowOf(ref, tables).map { it to null }
        val masks =
            if (candidates.isEmpty()) {
                rules.filter { it.pattern.matches(null, null, column) }.map { it.mask }
            } else {
                candidates.flatMap { (table, name) ->
                    rules.filter { it.pattern.matches(table.schema, table.name, name) }.map { it.mask }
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

    /** Whether the driver vouches for the column as one of a base table, under its own name. */
    private fun isPlainBaseColumn(
        column: ReportedColumn,
        facts: StatementFacts,
    ): Boolean =
        !facts.combinesQueries &&
            !column.table.isNullOrBlank() &&
            !column.column.isNullOrBlank() &&
            column.column.equals(column.label, ignoreCase = true) &&
            facts.aliases.none { it.equals(column.label, ignoreCase = true) } &&
            facts.tables.any { it.name.equals(column.table, ignoreCase = true) }
}
