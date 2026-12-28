package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.ResultTable
import java.math.BigInteger
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/** Binds parameters and reads results; kept apart so the gateway reads as the transaction it is. */
internal object Values {
    fun bind(
        statement: PreparedStatement,
        parameters: List<BindValue>,
    ) {
        parameters.forEachIndexed { index, value ->
            val position = index + 1
            when (value) {
                is BindValue.Text -> {
                    statement.setString(position, value.value)
                }

                is BindValue.Number -> {
                    value.value.toLongOrNull()?.let { statement.setLong(position, it) }
                        ?: statement.setBigDecimal(position, value.value.toBigDecimal())
                }

                is BindValue.Bool -> {
                    statement.setBoolean(position, value.value)
                }

                BindValue.Null -> {
                    statement.setNull(position, Types.NULL)
                }
            }
        }
    }

    fun read(
        rows: ResultSet,
        dialect: Dialect,
        request: QueryRequest,
        started: Long,
    ): Outcome<ResultTable> {
        val meta = rows.metaData
        val width = meta.columnCount
        val types = (1..width).map { meta.getColumnType(it) }
        val columns =
            (1..width).map {
                ResultColumn(
                    name = meta.getColumnLabel(it),
                    type = meta.getColumnTypeName(it) ?: "",
                    numeric = types[it - 1] in numericTypes,
                )
            }
        val builder = request.open(columns, (1..width).map { dialect.source(meta, it) })
        while (builder.acceptsMore() && rows.next()) {
            builder.add((1..width).map { value(rows, it, types[it - 1], dialect.typesPerValue) })
        }
        return builder.build(elapsedMs = (System.nanoTime() - started) / NANOS_PER_MILLI)
    }

    private fun value(
        rows: ResultSet,
        column: Int,
        type: Int,
        typesPerValue: Boolean,
    ): String? =
        when {
            type in binaryTypes -> {
                rows.getBytes(column)?.let(::hex)
            }

            // BIT is a truth value, a string of bits (PostgreSQL) or a number of up to 64 (MySQL): the driver knows.
            type == Types.BOOLEAN || type == Types.BIT -> {
                when (val value = rows.getObject(column)) {
                    is Boolean -> value.toString()
                    is ByteArray -> BigInteger(1, value).toString()
                    else -> rows.getString(column)
                }
            }

            typesPerValue -> {
                (rows.getObject(column) as? ByteArray)?.let(::hex) ?: rows.getString(column)
            }

            else -> {
                rows.getString(column)
            }
        }

    private fun hex(bytes: ByteArray): String =
        "0x" + bytes.take(MAX_BINARY_BYTES).joinToString("") { "%02x".format(it) } +
            if (bytes.size > MAX_BINARY_BYTES) "…[${bytes.size} bytes]" else ""

    private const val NANOS_PER_MILLI = 1_000_000L
    private const val MAX_BINARY_BYTES = 64

    private val numericTypes =
        setOf(
            Types.TINYINT,
            Types.SMALLINT,
            Types.INTEGER,
            Types.BIGINT,
            Types.REAL,
            Types.FLOAT,
            Types.DOUBLE,
            Types.NUMERIC,
            Types.DECIMAL,
        )

    private val binaryTypes = setOf(Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB)
}
