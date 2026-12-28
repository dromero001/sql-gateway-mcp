package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.ColumnInfo
import io.github.dromero001.sqlgateway.domain.ForeignKey
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.IndexInfo
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.flatMap
import io.github.dromero001.sqlgateway.domain.map
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.ResultSet
import java.sql.Types

/** A table as the engine spells it: its catalog, its container (schema, or catalog in MySQL) and its name. */
internal data class ResolvedTable(
    val catalog: String?,
    val container: String?,
    val name: String,
    val type: String,
    val remarks: String?,
)

/**
 * The catalog through `java.sql.DatabaseMetaData` (ADR 1). Names are matched as written first, then in upper and
 * lower case, so that `customers` finds H2's `CUSTOMERS`; JDBC's search patterns are escaped wherever an exact name
 * is meant.
 */
internal class Metadata(
    private val connection: Connection,
    private val dialect: Dialect,
) {
    private val meta: DatabaseMetaData = connection.metaData
    private val escape: String? = meta.searchStringEscape?.ifEmpty { null }

    fun schemas(): List<String> = containers().filterNot(dialect::isSystemSchema).sorted()

    fun tables(
        schema: String?,
        pattern: String?,
    ): Outcome<List<TableSummary>> =
        resolveSchema(schema).map { resolved ->
            val variants =
                if (pattern ==
                    null
                ) {
                    listOf("%")
                } else {
                    listOf(pattern, pattern.uppercase(), pattern.lowercase()).distinct()
                }
            val rows =
                variants
                    .asSequence()
                    .map { tableRows(resolved, it) }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
            val estimates = if (rows.isEmpty()) emptyMap() else dialect.estimatedRows(connection)
            rows
                .filter { resolved != null || it.container == null || !dialect.isSystemSchema(it.container) }
                .map { table ->
                    TableSummary(
                        schema = table.container,
                        name = table.name,
                        type = table.type,
                        estimatedRows = estimates[table.container?.lowercase() to table.name.lowercase()],
                        comment = table.remarks,
                    )
                }
        }

    fun resolve(
        schema: String?,
        table: String,
    ): Outcome<ResolvedTable> =
        resolveSchema(schema).flatMap { resolved ->
            val exact =
                listOf(table, table.uppercase(), table.lowercase())
                    .distinct()
                    .asSequence()
                    .map { name -> tableRows(resolved, escaped(name)).filter { it.name == name } }
                    .firstOrNull { it.isNotEmpty() }
            val rows = exact ?: tableRows(resolved, "%").filter { it.name.equals(table, ignoreCase = true) }
            val current =
                runCatching { if (dialect.schemasAreCatalogs) connection.catalog else connection.schema }
                    .getOrNull()
            val chosen =
                rows.firstOrNull { it.container != null && it.container == current }
                    ?: rows.firstOrNull { it.container == null || !dialect.isSystemSchema(it.container) }
                    ?: rows.firstOrNull()
            chosen?.let { Outcome.Success(it) } ?: Outcome.Failure(
                GatewayError.InvalidRequest(
                    "no table or view '$table'${schema?.let {
                        " in schema '$it'"
                    }.orEmpty()}; list_tables shows what exists",
                ),
            )
        }

    fun describe(
        schema: String?,
        table: String,
    ): Outcome<TableDescription> =
        resolve(schema, table).map { resolved ->
            val catalog = if (dialect.schemasAreCatalogs) resolved.container else resolved.catalog
            val schemaName = if (dialect.schemasAreCatalogs) null else resolved.container
            TableDescription(
                schema = resolved.container,
                name = resolved.name,
                type = resolved.type,
                columns = columns(catalog, schemaName, resolved.name),
                primaryKey =
                    meta
                        .getPrimaryKeys(catalog, schemaName, resolved.name)
                        .rows {
                            getShort("KEY_SEQ") to getString("COLUMN_NAME")
                        }.sortedBy { it.first }
                        .map { it.second },
                foreignKeysOut = foreignKeys(meta.getImportedKeys(catalog, schemaName, resolved.name)),
                foreignKeysIn = foreignKeys(meta.getExportedKeys(catalog, schemaName, resolved.name)),
                indexes = indexes(catalog, schemaName, resolved.name),
                comment = resolved.remarks,
            )
        }

    private fun containers(): List<String> =
        if (dialect.schemasAreCatalogs) {
            meta.catalogs.rows { getString("TABLE_CAT") }
        } else {
            meta.schemas.rows { getString("TABLE_SCHEM") }
        }.filterNotNull()

    /** The schema as the engine spells it; engines without schemas (SQLite) ignore it. */
    private fun resolveSchema(schema: String?): Outcome<String?> {
        if (schema == null) return Outcome.Success(null)
        val all = containers()
        if (all.isEmpty()) return Outcome.Success(null)
        val match = all.firstOrNull { it == schema } ?: all.firstOrNull { it.equals(schema, ignoreCase = true) }
        return match?.let { Outcome.Success(it) }
            ?: Outcome.Failure(GatewayError.InvalidRequest("no schema '$schema'; list_schemas shows what exists"))
    }

    private fun tableRows(
        container: String?,
        namePattern: String,
    ): List<ResolvedTable> {
        val catalog = if (dialect.schemasAreCatalogs) container else null
        val schemaPattern = if (dialect.schemasAreCatalogs) null else container?.let(::escaped)
        return meta
            .getTables(catalog, schemaPattern, namePattern, null)
            .rows {
                ResolvedTable(
                    catalog = getString("TABLE_CAT"),
                    container = if (dialect.schemasAreCatalogs) getString("TABLE_CAT") else getString("TABLE_SCHEM"),
                    name = getString("TABLE_NAME"),
                    type = getString("TABLE_TYPE").orEmpty(),
                    remarks = getString("REMARKS")?.ifBlank { null },
                )
            }.filter { table ->
                val type = table.type.uppercase()
                ("TABLE" in type || "VIEW" in type) && "SYSTEM" !in type && "TEMPORARY" !in type
            }
    }

    private fun columns(
        catalog: String?,
        schema: String?,
        table: String,
    ): List<ColumnInfo> =
        meta
            .getColumns(catalog, schema?.let(::escaped), escaped(table), "%")
            .rows {
                getInt("ORDINAL_POSITION") to
                    ColumnInfo(
                        name = getString("COLUMN_NAME"),
                        type =
                            typeOf(
                                getString("TYPE_NAME").orEmpty(),
                                getInt("DATA_TYPE"),
                                getInt("COLUMN_SIZE"),
                                getInt("DECIMAL_DIGITS"),
                            ),
                        nullable =
                            when (getInt("NULLABLE")) {
                                DatabaseMetaData.columnNoNulls -> false
                                DatabaseMetaData.columnNullable -> true
                                else -> null
                            },
                        default = getString("COLUMN_DEF"),
                        comment = getString("REMARKS")?.ifBlank { null },
                    )
            }.sortedBy { it.first }
            .map { it.second }

    private fun typeOf(
        name: String,
        type: Int,
        size: Int,
        digits: Int,
    ): String =
        when {
            "(" in name -> name
            type in sizedTypes && size in 1..MAX_SHOWN_SIZE -> "$name($size)"
            type in decimalTypes && size > 0 -> "$name($size, $digits)"
            else -> name
        }

    private fun foreignKeys(keys: ResultSet): List<ForeignKey> {
        val rows =
            keys.rows {
                KeyRow(
                    name = getString("FK_NAME"),
                    sequence = getShort("KEY_SEQ").toInt(),
                    fromSchema = getString("FKTABLE_SCHEM") ?: getString("FKTABLE_CAT"),
                    fromTable = getString("FKTABLE_NAME"),
                    fromColumn = getString("FKCOLUMN_NAME"),
                    toSchema = getString("PKTABLE_SCHEM") ?: getString("PKTABLE_CAT"),
                    toTable = getString("PKTABLE_NAME"),
                    toColumn = getString("PKCOLUMN_NAME"),
                )
            }
        // Drivers sort the rows by table and position, so the columns of two keys between the same tables alternate.
        val groups = mutableListOf<MutableList<KeyRow>>()
        rows.forEach { row ->
            val open = groups.firstOrNull { it.size == row.sequence - 1 && continues(it.first(), row) }
            if (open != null) open += row else groups += mutableListOf(row)
        }
        return groups.map { group ->
            val first = group.first()
            ForeignKey(
                name = first.name,
                fromSchema = first.fromSchema,
                fromTable = first.fromTable,
                fromColumns = group.map { it.fromColumn },
                toSchema = first.toSchema,
                toTable = first.toTable,
                toColumns = group.map { it.toColumn },
            )
        }
    }

    /** Whether [row] is the next column of the same multi-column key that [first] starts. */
    private fun continues(
        first: KeyRow,
        row: KeyRow,
    ) = first.name == row.name && first.fromSchema == row.fromSchema && first.fromTable == row.fromTable &&
        first.toSchema == row.toSchema && first.toTable == row.toTable

    private fun indexes(
        catalog: String?,
        schema: String?,
        table: String,
    ): List<IndexInfo> =
        meta
            .getIndexInfo(catalog, schema, table, false, true)
            .rows {
                if (getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) {
                    null
                } else {
                    Triple(getString("INDEX_NAME"), getString("COLUMN_NAME"), getBoolean("NON_UNIQUE"))
                }
            }.filterNotNull()
            .filter { it.first != null && it.second != null }
            .groupBy { it.first!! }
            .map { (name, columns) -> IndexInfo(name, columns.map { it.second!! }, unique = !columns.first().third) }

    private fun escaped(name: String): String =
        escape?.let { e -> name.replace(e, e + e).replace("_", e + "_").replace("%", e + "%") } ?: name

    private fun <T> ResultSet.rows(read: ResultSet.() -> T): List<T> = use { buildList { while (next()) add(read()) } }

    private data class KeyRow(
        val name: String?,
        val sequence: Int,
        val fromSchema: String?,
        val fromTable: String,
        val fromColumn: String,
        val toSchema: String?,
        val toTable: String,
        val toColumn: String,
    )

    private companion object {
        const val MAX_SHOWN_SIZE = 65_535
        val sizedTypes = setOf(Types.CHAR, Types.VARCHAR, Types.NCHAR, Types.NVARCHAR, Types.BINARY, Types.VARBINARY)
        val decimalTypes = setOf(Types.DECIMAL, Types.NUMERIC)
    }
}
