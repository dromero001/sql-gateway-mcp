package io.github.dromero001.sqlgateway.adapters.mcp

import io.github.dromero001.sqlgateway.application.ConnectionOverview
import io.github.dromero001.sqlgateway.domain.ForeignKey
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.LimitHit
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.WriteAccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The JSON the tools return, built to cost the model few tokens: no pretty-printing, no empty fields, a result as
 * column pairs and row arrays. Cell values stay inside `rows`, apart from everything the server says itself (ADR 6).
 * One function per kind of answer, hence their number.
 */
@Suppress("TooManyFunctions")
internal object Formats {
    fun table(table: ResultTable): JsonObject =
        buildJsonObject {
            put(
                "columns",
                JsonArray(table.columns.map { JsonArray(listOf(JsonPrimitive(it.name), JsonPrimitive(it.type))) }),
            )
            put(
                "rows",
                JsonArray(
                    table.rows.map { row ->
                        JsonArray(row.mapIndexed { index, value -> cell(value, table.columns[index].numeric) })
                    },
                ),
            )
            put("rowCount", table.rows.size)
            put("truncated", table.truncated)
            if (table.truncated) {
                putJsonArray(
                    "truncatedBy",
                ) { LimitHit.entries.filter { it in table.truncatedBy }.forEach { add(it.name.lowercase()) } }
                put("hint", hint(table.truncatedBy))
            }
            if (table.maskedColumns.isNotEmpty()) {
                putJsonArray("masked") { table.maskedColumns.forEach { add(it) } }
            }
            put("elapsedMs", table.elapsedMs)
        }

    fun error(error: GatewayError): JsonObject =
        buildJsonObject {
            put("error", error::class.simpleName)
            put("message", error.message)
        }

    fun connections(overviews: List<ConnectionOverview>): JsonObject =
        buildJsonObject {
            put(
                "connections",
                JsonArray(
                    overviews.map { overview ->
                        buildJsonObject {
                            put("name", overview.name)
                            put("engine", overview.engine)
                            put("url", overview.url)
                            overview.status?.let { status ->
                                put("product", "${status.product} ${status.version}")
                                put("readOnlyTransaction", status.readOnlyTransaction)
                                put("account", account(status.writeAccess))
                            }
                            putJsonArray("warnings") { overview.warnings.forEach { add(it) } }
                        }
                    },
                ),
            )
        }

    fun schemas(schemas: List<String>): JsonObject =
        buildJsonObject {
            putJsonArray("schemas") { schemas.forEach { add(it) } }
        }

    fun tables(tables: List<TableSummary>): JsonObject =
        buildJsonObject {
            put(
                "tables",
                JsonArray(
                    tables.map { table ->
                        buildJsonObject {
                            putIfPresent("schema", table.schema)
                            put("name", table.name)
                            put("type", table.type)
                            table.estimatedRows?.let { put("estimatedRows", it) }
                            putIfPresent("comment", table.comment)
                        }
                    },
                ),
            )
        }

    fun description(table: TableDescription): JsonObject =
        buildJsonObject {
            putIfPresent("schema", table.schema)
            put("name", table.name)
            put("type", table.type)
            putIfPresent("comment", table.comment)
            put(
                "columns",
                JsonArray(
                    table.columns.map { column ->
                        buildJsonObject {
                            put("name", column.name)
                            put("type", column.type)
                            column.nullable?.let { put("nullable", it) }
                            putIfPresent("default", column.default)
                            putIfPresent("comment", column.comment)
                        }
                    },
                ),
            )
            if (table.primaryKey.isNotEmpty()) putJsonArray("primaryKey") { table.primaryKey.forEach { add(it) } }
            if (table.foreignKeysOut.isNotEmpty()) put("foreignKeys", keys(table.foreignKeysOut))
            if (table.foreignKeysIn.isNotEmpty()) put("referencedBy", keys(table.foreignKeysIn))
            if (table.indexes.isNotEmpty()) {
                put(
                    "indexes",
                    JsonArray(
                        table.indexes.map { index ->
                            buildJsonObject {
                                put("name", index.name)
                                putJsonArray("columns") { index.columns.forEach { add(it) } }
                                put("unique", index.unique)
                            }
                        },
                    ),
                )
            }
        }

    private fun keys(keys: List<ForeignKey>): JsonArray =
        buildJsonArray {
            keys.forEach { key ->
                add(
                    buildJsonObject {
                        put("from", reference(key.fromSchema, key.fromTable, key.fromColumns))
                        put("to", reference(key.toSchema, key.toTable, key.toColumns))
                    },
                )
            }
        }

    private fun reference(
        schema: String?,
        table: String,
        columns: List<String>,
    ) = listOfNotNull(schema, table).joinToString(".") + columns.joinToString(", ", "(", ")")

    private fun account(access: WriteAccess): String =
        when (access) {
            is WriteAccess.ReadOnly -> "read-only: ${access.evidence}"
            is WriteAccess.CanWrite -> "can write: ${access.reasons.joinToString("; ")}"
            is WriteAccess.Unknown -> "unknown: ${access.reason}"
        }

    private fun hint(hits: Set<LimitHit>): String =
        buildList {
            if (LimitHit.MAX_ROWS in hits || LimitHit.MAX_RESPONSE_CHARS in hits) {
                add("This is a partial result: narrow it with WHERE, fewer columns or aggregates.")
            }
            if (LimitHit.MAX_CELL_CHARS in hits) add("Long values were cut; select a substring to read more.")
        }.joinToString(" ")

    /** A numeric column's values go out as JSON numbers; anything else, or anything unparseable, as a string. */
    private fun cell(
        value: String?,
        numeric: Boolean,
    ): JsonElement =
        when {
            value == null -> JsonNull
            numeric && value.toBigDecimalOrNull() != null -> JsonPrimitive(value.toBigDecimal())
            else -> JsonPrimitive(value)
        }

    private fun JsonObjectBuilder.putIfPresent(
        key: String,
        value: String?,
    ) {
        if (value != null) put(key, value)
    }
}
