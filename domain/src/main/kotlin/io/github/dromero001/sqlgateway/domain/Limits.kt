package io.github.dromero001.sqlgateway.domain

/**
 * The server-side limits applied to every call (ADR 3): the statement timeout, the maximum number of rows, the
 * maximum characters per cell and the maximum characters of a whole response.
 */
data class Limits(
    val timeoutSeconds: Int,
    val maxRows: Int,
    val maxCellChars: Int,
    val maxResponseChars: Int,
) {
    companion object {
        val DEFAULTS = Limits(timeoutSeconds = 30, maxRows = 200, maxCellChars = 1_000, maxResponseChars = 60_000)

        /** A day, a million rows and results of 100 MB: beyond them a number is a mistake, or overflows downstream. */
        private val maximums =
            mapOf(
                "timeout_seconds" to 86_400,
                "max_rows" to 1_000_000,
                "max_cell_chars" to 100_000_000,
                "max_response_chars" to 100_000_000,
            )

        fun of(
            timeoutSeconds: Int,
            maxRows: Int,
            maxCellChars: Int,
            maxResponseChars: Int,
        ): Outcome<Limits> {
            val values =
                mapOf(
                    "timeout_seconds" to timeoutSeconds,
                    "max_rows" to maxRows,
                    "max_cell_chars" to maxCellChars,
                    "max_response_chars" to maxResponseChars,
                )
            val invalid = values.entries.firstOrNull { it.value <= 0 }
            val excessive = values.entries.firstOrNull { it.value > maximums.getValue(it.key) }
            return if (excessive != null) {
                Outcome.Failure(
                    GatewayError.InvalidRequest(
                        "${excessive.key} must be at most ${maximums.getValue(excessive.key)}, not ${excessive.value}",
                    ),
                )
            } else if (invalid != null) {
                Outcome.Failure(
                    GatewayError.InvalidRequest("${invalid.key} must be a positive number, not ${invalid.value}"),
                )
            } else {
                Outcome.Success(Limits(timeoutSeconds, maxRows, maxCellChars, maxResponseChars))
            }
        }
    }
}

/** The limits a connection sets for itself; the ones it leaves out come from the global defaults. */
data class LimitOverrides(
    val timeoutSeconds: Int? = null,
    val maxRows: Int? = null,
    val maxCellChars: Int? = null,
    val maxResponseChars: Int? = null,
) {
    fun over(base: Limits): Limits =
        Limits(
            timeoutSeconds = timeoutSeconds ?: base.timeoutSeconds,
            maxRows = maxRows ?: base.maxRows,
            maxCellChars = maxCellChars ?: base.maxCellChars,
            maxResponseChars = maxResponseChars ?: base.maxResponseChars,
        )
}
