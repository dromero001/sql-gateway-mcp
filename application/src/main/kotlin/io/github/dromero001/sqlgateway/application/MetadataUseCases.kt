package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.domain.ConnectionStatus
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.WriteAccess
import io.github.dromero001.sqlgateway.domain.flatMap

/** A connection as `list_connections` shows it: no credentials, its live status and anything worth a warning. */
data class ConnectionOverview(
    val name: String,
    val engine: String,
    val url: String,
    val status: ConnectionStatus?,
    val warnings: List<String>,
)

/** `list_connections`: the configured connections, with the read-only status of each (ADR 2, layer 3). */
class ListConnections(
    private val directory: ConnectionDirectory,
    private val catalog: DatabaseCatalog,
    private val auditor: Auditor,
) {
    fun execute(client: String): Outcome<List<ConnectionOverview>> =
        auditor.record(
            Call("list_connections", client, null),
            Outcome.Success(
                directory.profiles.map { profile ->
                    val status = catalog.status(profile.name)
                    ConnectionOverview(
                        name = profile.name.value,
                        engine = profile.engine.displayName,
                        url = profile.displayUrl,
                        status = (status as? Outcome.Success)?.value,
                        warnings = ConnectionWarnings.of(status),
                    )
                },
            ),
        )
}

/** The warnings a connection's status deserves: unreachable, an account that can write, or one not checked. */
object ConnectionWarnings {
    fun of(status: Outcome<ConnectionStatus>): List<String> =
        when (status) {
            is Outcome.Failure -> {
                listOf("The database could not be reached: ${status.error.message}")
            }

            is Outcome.Success -> {
                when (val access = status.value.writeAccess) {
                    is WriteAccess.ReadOnly -> {
                        emptyList()
                    }

                    is WriteAccess.CanWrite -> {
                        listOf(
                            "The account can write (${access.reasons.joinToString("; ")}). The server refuses " +
                                "writes, but the real guarantee is a read-only account.",
                        )
                    }

                    is WriteAccess.Unknown -> {
                        listOf(
                            "The server could not check whether the account can write (${access.reason}). Make sure " +
                                "it is a read-only account.",
                        )
                    }
                }
            }
        }
}

/** `list_schemas`. */
class ListSchemas(
    private val directory: ConnectionDirectory,
    private val catalog: DatabaseCatalog,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
    ): Outcome<List<String>> =
        auditor.record(
            Call("list_schemas", client, connection),
            directory.find(connection).flatMap { catalog.schemas(it.name) },
        )
}

/** `list_tables`, optionally of one schema and matching a LIKE pattern. */
class ListTables(
    private val directory: ConnectionDirectory,
    private val catalog: DatabaseCatalog,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
        schema: String?,
        pattern: String?,
    ): Outcome<List<TableSummary>> =
        auditor.record(
            Call("list_tables", client, connection),
            directory.find(connection).flatMap { catalog.tables(it.name, schema, pattern) },
        )
}

/** `describe_table`. */
class DescribeTable(
    private val directory: ConnectionDirectory,
    private val catalog: DatabaseCatalog,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
        schema: String?,
        table: String,
    ): Outcome<TableDescription> =
        auditor.record(
            Call("describe_table", client, connection),
            directory.find(connection).flatMap { catalog.describe(it.name, schema, table) },
        )
}
