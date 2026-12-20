package io.github.dromero001.sqlgateway.domain

/**
 * A pattern over the source of a column: `table.column` or `schema.table.column`, where any part may be `*`.
 * Matching ignores case, and a part the driver could not report matches, so that masking errs on the safe side (ADR 4).
 */
data class ColumnPattern(
    val schema: String?,
    val table: String,
    val column: String,
) {
    fun matches(
        schema: String?,
        table: String?,
        column: String?,
    ): Boolean = part(this.schema, schema) && part(this.table, table) && part(this.column, column)

    private fun part(
        pattern: String?,
        actual: String?,
    ) = pattern == null || pattern == "*" || actual.isNullOrBlank() || pattern.equals(actual, ignoreCase = true)

    override fun toString() = listOfNotNull(schema, table, column).joinToString(".")

    companion object {
        private const val TWO_PARTS = 2
        private const val THREE_PARTS = 3

        fun parse(text: String): Outcome<ColumnPattern> {
            val parts = text.split('.')
            return when {
                parts.any { it.isBlank() } || parts.size !in TWO_PARTS..THREE_PARTS -> {
                    Outcome.Failure(
                        GatewayError.InvalidRequest(
                            "a masking pattern is [schema.]table.column, any part may be *; '$text' is not",
                        ),
                    )
                }

                parts.size == TWO_PARTS -> {
                    Outcome.Success(ColumnPattern(null, parts[0], parts[1]))
                }

                else -> {
                    Outcome.Success(ColumnPattern(parts[0], parts[1], parts[2]))
                }
            }
        }
    }
}
