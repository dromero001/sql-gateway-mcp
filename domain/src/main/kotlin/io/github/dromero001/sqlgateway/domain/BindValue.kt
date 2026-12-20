package io.github.dromero001.sqlgateway.domain

/** A bind parameter of a query, bound by position; values never become part of the SQL text. */
sealed interface BindValue {
    data class Text(
        val value: String,
    ) : BindValue

    /** A number in its decimal text form, bound without loss of precision. */
    data class Number(
        val value: String,
    ) : BindValue

    data class Bool(
        val value: Boolean,
    ) : BindValue

    data object Null : BindValue
}
