package io.github.dromero001.sqlgateway.domain

/** What the classifier made of a statement: either the facts about it, or why it could not be parsed. */
sealed interface Classification {
    data class Parsed(
        val facts: StatementFacts,
    ) : Classification

    data class Unparseable(
        val reason: String,
    ) : Classification
}

/** The kind of a statement, as far as the read-only policy is concerned. */
sealed interface StatementKind {
    /** SELECT, WITH … SELECT, VALUES, or a set operation over them. */
    data object Query : StatementKind

    /** EXPLAIN of a query. */
    data object ExplainOfQuery : StatementKind

    /** Anything else, named as the parser saw it (DELETE, CALL, EXPLAIN DELETE…). */
    data class Other(
        val name: String,
    ) : StatementKind
}

/** A table a statement reads, as written (unquoted), with its alias if it has one. */
data class TableRef(
    val schema: String?,
    val name: String,
    val alias: String? = null,
)

/**
 * A column a statement reads, as written: the qualifier is a table name or alias. The name `*` stands for the whole
 * row: every column of the qualifier's table, or of all the tables.
 */
data class ColumnRef(
    val qualifier: String?,
    val name: String,
)

/** An item of the top-level select list. */
sealed interface OutputItem {
    /** `*` or `t.*`. */
    data class Star(
        val qualifier: String?,
    ) : OutputItem

    /** A plain column, possibly renamed. */
    data class Column(
        val ref: ColumnRef,
    ) : OutputItem

    /** Anything computed, with every column it reads (including those inside subqueries). */
    data class Expression(
        val reads: Set<ColumnRef>,
    ) : OutputItem
}

/**
 * The facts the classifier reports about a parsed statement. The classifier only describes; [QueryPolicy] decides
 * whether the statement may run and [MaskingPolicy] which output columns to mask.
 */
data class StatementFacts(
    val kind: StatementKind,
    val statementCount: Int = 1,
    /** Base tables read anywhere in the statement; names of CTEs are not tables. */
    val tables: List<TableRef> = emptyList(),
    /** Every column reference anywhere, and any other name the classifier could not place. */
    val columns: Set<ColumnRef> = emptySet(),
    /** Every function called, as written (possibly with a schema). */
    val functions: Set<String> = emptySet(),
    /** The top-level select list, or null when the output positions cannot be known (set operations, VALUES…). */
    val outputs: List<OutputItem>? = null,
    /** Whether a FROM clause reads a subquery, a CTE or a table function, whose columns are not base columns. */
    val derivedSources: Boolean = false,
    /** Every name given to an output column anywhere: select-item aliases and CTE or derived-table column lists. */
    val aliases: Set<String> = emptySet(),
    /** Whether any part combines queries (UNION, INTERSECT, EXCEPT), so a column has several sources. */
    val combinesQueries: Boolean = false,
    val dataModifyingCte: Boolean = false,
    val selectInto: Boolean = false,
    val lockingClause: Boolean = false,
    val sequenceAccess: Boolean = false,
    /** A MySQL conditional comment (`/*! … */`), whose content MySQL and MariaDB execute. */
    val conditionalComment: Boolean = false,
    /** A `--` not followed by a space: a comment to the parser, but an operator to MySQL and MariaDB. */
    val ambiguousComment: Boolean = false,
    /** A word that starts a second statement in Transact-SQL, where no semicolon has to come between them. */
    val strayVerb: String? = null,
)
