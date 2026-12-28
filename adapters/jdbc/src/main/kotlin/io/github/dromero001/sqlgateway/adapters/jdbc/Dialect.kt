package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.WriteAccess
import java.sql.Connection
import java.sql.ResultSetMetaData
import java.sql.SQLException
import java.sql.SQLFeatureNotSupportedException
import java.sql.SQLTimeoutException

/**
 * What JDBC does not cover, per engine (ADR 1): identifier quoting, the read-only session (ADR 2, layer 2), the
 * explain command, the privilege check (layer 3), where a result column comes from, and cheap row estimates.
 */
internal abstract class Dialect(
    val engine: Engine,
) {
    /** How the second read-only layer is applied, in words, for `list_connections` and `--check-config`. */
    abstract val readOnlyTransaction: String

    /** MySQL and MariaDB call their databases catalogs; the tools call them schemas. */
    open val schemasAreCatalogs: Boolean = false

    /** Whether each value has its own type, whatever its column says, as in SQLite. */
    open val typesPerValue: Boolean = false

    open fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    open fun isSystemSchema(name: String): Boolean = name.lowercase() in setOf("information_schema")

    /** The URL the connection opens, with any read-only setting the engine takes there. */
    open fun url(url: String): String = url

    /** Driver properties that keep the connection safe; they override any from the configuration. */
    open fun properties(): Map<String, String> = emptyMap()

    /** Properties the configuration may set and the dialect only defaults. */
    open fun defaults(): Map<String, String> = emptyMap()

    /** Statements run first in every transaction: the engine's read-only mode and its own statement timeout. */
    open fun sessionStatements(timeoutSeconds: Int): List<String> = emptyList()

    fun beginReadOnly(
        connection: Connection,
        timeoutSeconds: Int,
    ) {
        connection.autoCommit = false
        try {
            connection.isReadOnly = true
        } catch (_: SQLFeatureNotSupportedException) {
            // A driver without a read-only hint: the rollback and the engine statements below still apply.
        }
        sessionStatements(timeoutSeconds).forEach { sql -> connection.createStatement().use { it.execute(sql) } }
    }

    /** The statement that asks for the plan of [sql], or null when the engine offers none through JDBC. */
    open fun explain(sql: String): String? = "EXPLAIN $sql"

    /**
     * Session statements that switch plans on and off around the query itself (SQL Server's SHOWPLAN), or null when
     * [explain] wraps the query. Such a session runs the query as a plain statement, so it takes no bind parameters.
     */
    open val explainSession: Pair<String, String>? = null

    /** What the account can do; queries run inside the read-only transaction. */
    abstract fun writeAccess(
        connection: Connection,
        url: String,
    ): WriteAccess

    open fun source(
        meta: ResultSetMetaData,
        column: Int,
    ): ReportedColumn =
        ReportedColumn(
            label = meta.getColumnLabel(column),
            schema = meta.getSchemaName(column)?.ifBlank { null },
            table = meta.getTableName(column)?.ifBlank { null },
            column = meta.getColumnName(column)?.ifBlank { null },
        )

    /** Row-count estimates by (schema, table), lower-cased, where the engine keeps them; empty otherwise. */
    open fun estimatedRows(connection: Connection): Map<Pair<String?, String>, Long> = emptyMap()

    open fun isTimeout(exception: SQLException): Boolean =
        exception is SQLTimeoutException ||
            exception.sqlState in timeoutStates ||
            exception.errorCode in timeoutCodes

    protected fun Connection.strings(sql: String): List<List<String?>> =
        createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                val width = rows.metaData.columnCount
                buildList { while (rows.next()) add((1..width).map { rows.getString(it) }) }
            }
        }

    protected fun Connection.estimates(sql: String): Map<Pair<String?, String>, Long> =
        runCatching {
            strings(sql)
                .mapNotNull { (schema, table, rows) ->
                    val count = rows?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 } ?: return@mapNotNull null
                    (schema?.lowercase() to table!!.lowercase()) to count
                }.toMap()
        }.getOrDefault(emptyMap())

    private companion object {
        val timeoutStates = setOf("57014", "HY008", "70100")

        /** MySQL's max_execution_time, MariaDB's max_statement_time, and an interrupted query. */
        val timeoutCodes = setOf(3024, 1969, 1317)
    }
}

internal object Dialects {
    fun of(url: String): Dialect =
        when (Engine.fromJdbcUrl(url)) {
            Engine.POSTGRESQL -> PostgresDialect
            Engine.MYSQL -> MysqlDialect(Engine.MYSQL)
            Engine.MARIADB -> MysqlDialect(Engine.MARIADB)
            Engine.SQLSERVER -> SqlServerDialect
            Engine.SQLITE -> SqliteDialect
            Engine.H2 -> H2Dialect(url)
            Engine.GENERIC -> GenericDialect
        }
}
