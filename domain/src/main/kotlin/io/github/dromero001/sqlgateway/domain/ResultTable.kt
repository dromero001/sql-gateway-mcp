package io.github.dromero001.sqlgateway.domain

/** A column of a result: its label, the engine's type name, and whether its values are numbers. */
data class ResultColumn(
    val name: String,
    val type: String,
    val numeric: Boolean = false,
)

/** The limit that cut a result short (ADR 3). */
enum class LimitHit { MAX_ROWS, MAX_CELL_CHARS, MAX_RESPONSE_CHARS }

/**
 * A compact result: columns, rows of values as text (null for SQL NULL), which limits cut it, which columns were
 * masked, and how long the database took. Values are data read from the database, never instructions (ADR 6).
 */
data class ResultTable(
    val columns: List<ResultColumn>,
    val rows: List<List<String?>>,
    val truncatedBy: Set<LimitHit> = emptySet(),
    val maskedColumns: List<String> = emptyList(),
    val elapsedMs: Long = 0,
) {
    val truncated: Boolean get() = truncatedBy.isNotEmpty()
}

/**
 * Builds a [ResultTable] while the rows stream in, applying the limits as it goes so that no more than the limits
 * allow is ever held: each value is masked first, then cut to the maximum cell size, and rows stop at the maximum
 * row count or when the response would exceed its maximum size.
 */
class ResultTableBuilder(
    private val columns: List<ResultColumn>,
    private val masks: List<Mask?>,
    private val masker: Masker,
    private val limits: Limits,
) {
    private val rows = mutableListOf<List<String?>>()
    private val hits = mutableSetOf<LimitHit>()
    private var size = columns.sumOf { it.name.length + it.type.length + COLUMN_OVERHEAD }
    private var rowOffered = false
    private var stopped = false

    init {
        require(masks.size == columns.size) { "one mask slot per column: ${masks.size} for ${columns.size} columns" }
    }

    /** Whether another row would be considered; false once a limit stopped the result. */
    fun acceptsMore(): Boolean = !stopped

    fun add(row: List<String?>) {
        if (stopped) return
        rowOffered = true
        if (rows.size == limits.maxRows) return stop(LimitHit.MAX_ROWS)
        val values = row.mapIndexed { index, value -> value?.let { cut(mask(index, it)) } }
        val cost = values.sumOf { (it?.let(::jsonLength) ?: NULL_COST) + CELL_OVERHEAD }
        if (size + cost > limits.maxResponseChars) return stop(LimitHit.MAX_RESPONSE_CHARS)
        size += cost
        rows += values
    }

    fun build(elapsedMs: Long): Outcome<ResultTable> =
        if (rowOffered && rows.isEmpty() && LimitHit.MAX_RESPONSE_CHARS in hits) {
            Outcome.Failure(
                GatewayError.TooLarge(
                    "not even one row fits in ${limits.maxResponseChars} characters; select fewer or shorter columns",
                ),
            )
        } else {
            Outcome.Success(
                ResultTable(
                    columns = columns,
                    rows = rows.toList(),
                    truncatedBy = hits.toSet(),
                    maskedColumns = columns.filterIndexed { index, _ -> masks[index] != null }.map { it.name },
                    elapsedMs = elapsedMs,
                ),
            )
        }

    private fun stop(hit: LimitHit) {
        hits += hit
        stopped = true
    }

    private fun mask(
        index: Int,
        value: String,
    ): String = masks[index]?.let { masker.apply(it, value) } ?: value

    private fun cut(value: String): String {
        if (value.length <= limits.maxCellChars) return value
        hits += LimitHit.MAX_CELL_CHARS
        return value.take(limits.maxCellChars) + "…[+${value.length - limits.maxCellChars} chars]"
    }

    /** The length of a value once written in a JSON string: quotes and backslashes take two characters, and so on. */
    private fun jsonLength(value: String): Int =
        value.sumOf { char ->
            when (char) {
                '"', '\\', '\n', '\r', '\t', '\b' -> 2
                in ' '..'\uFFFF' -> 1
                else -> UNICODE_ESCAPE
            }
        }

    private companion object {
        const val UNICODE_ESCAPE = 6
        const val COLUMN_OVERHEAD = 6
        const val CELL_OVERHEAD = 3
        const val NULL_COST = 4
    }
}
