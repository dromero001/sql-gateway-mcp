package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.application.port.QueryExecutor
import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.application.port.SecretResolver
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionStatus
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.JdbcUrl
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.WriteAccess
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.Statement
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The [DatabaseCatalog] and [QueryExecutor] over JDBC. Every call opens its own connection, starts a read-only
 * transaction (ADR 2, layer 2), does its work within the limits (ADR 3) and rolls back, whatever happened. Only the
 * connections in the configuration can be reached (ADR 5), and their passwords are resolved here, at connection time.
 */
class JdbcGateway(
    settings: List<JdbcConnectionSettings>,
    private val secrets: SecretResolver,
    private val drivers: DriverLocator = DriverLocator(),
) : DatabaseCatalog,
    QueryExecutor,
    AutoCloseable {
    private val connections = settings.associateBy { it.name }
    private val watchdog =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "sql-gateway-timeouts").apply { isDaemon = true }
        }

    override fun status(connection: ConnectionName): Outcome<ConnectionStatus> =
        readOnly(connection, METADATA_TIMEOUT_SECONDS) { jdbc, dialect, settings ->
            val meta = jdbc.metaData
            val access =
                try {
                    dialect.writeAccess(jdbc, settings.url)
                } catch (exception: SQLException) {
                    WriteAccess.Unknown("the privilege check failed: ${clean(exception.message)}")
                }
            Outcome.Success(
                ConnectionStatus(
                    meta.databaseProductName,
                    meta.databaseProductVersion,
                    dialect.readOnlyTransaction,
                    access,
                ),
            )
        }

    override fun schemas(connection: ConnectionName): Outcome<List<String>> =
        readOnly(connection, METADATA_TIMEOUT_SECONDS) { jdbc, dialect, _ ->
            Outcome.Success(Metadata(jdbc, dialect).schemas())
        }

    override fun tables(
        connection: ConnectionName,
        schema: String?,
        pattern: String?,
    ): Outcome<List<TableSummary>> =
        readOnly(
            connection,
            METADATA_TIMEOUT_SECONDS,
        ) { jdbc, dialect, _ -> Metadata(jdbc, dialect).tables(schema, pattern) }

    override fun describe(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<TableDescription> =
        readOnly(
            connection,
            METADATA_TIMEOUT_SECONDS,
        ) { jdbc, dialect, _ -> Metadata(jdbc, dialect).describe(schema, table) }

    override fun sampleStatement(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<String> =
        readOnly(connection, METADATA_TIMEOUT_SECONDS) { jdbc, dialect, _ ->
            Metadata(jdbc, dialect).resolve(schema, table).let { outcome ->
                when (outcome) {
                    is Outcome.Failure -> {
                        outcome
                    }

                    is Outcome.Success -> {
                        Outcome.Success(
                            "SELECT * FROM " +
                                listOfNotNull(
                                    outcome.value.container,
                                    outcome.value.name,
                                ).joinToString(".") { dialect.quote(it) },
                        )
                    }
                }
            }
        }

    override fun query(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable> =
        readOnly(connection, request.limits.timeoutSeconds) { jdbc, dialect, _ ->
            jdbc.prepareStatement(request.sql).use { statement ->
                Values.bind(statement, request.parameters)
                run(statement, dialect, request) { statement.execute() }
            }
        }

    override fun explain(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable> =
        readOnly(connection, request.limits.timeoutSeconds) { jdbc, dialect, _ ->
            val sql =
                dialect.explain(request.sql)
                    ?: return@readOnly Outcome.Failure(
                        GatewayError.InvalidRequest("explain_query is not available for ${dialect.engine.displayName}"),
                    )
            val session = dialect.explainSession
            when {
                session == null -> {
                    jdbc.prepareStatement(sql).use { statement ->
                        Values.bind(statement, request.parameters)
                        run(statement, dialect, request) { statement.execute() }
                    }
                }

                request.parameters.isNotEmpty() -> {
                    Outcome.Failure(
                        GatewayError.InvalidRequest(
                            "explain_query on ${dialect.engine.displayName} takes no parameters; " +
                                "write the values inline",
                        ),
                    )
                }

                else -> {
                    jdbc.createStatement().use { statement ->
                        statement.execute(session.first)
                        try {
                            run(statement, dialect, request) { statement.execute(sql) }
                        } finally {
                            statement.execute(session.second)
                        }
                    }
                }
            }
        }

    override fun close() {
        watchdog.shutdownNow()
    }

    /** Runs a statement under the limits: a JDBC timeout, a watchdog that cancels it, and a row cap. */
    private fun run(
        statement: Statement,
        dialect: Dialect,
        request: QueryRequest,
        execute: () -> Boolean,
    ): Outcome<ResultTable> {
        val limits = request.limits
        statement.queryTimeout = limits.timeoutSeconds
        statement.maxRows = limits.maxRows + 1
        statement.fetchSize = minOf(limits.maxRows + 1, MAX_FETCH_SIZE)
        val timedOut = AtomicBoolean(false)
        val cancel =
            watchdog.schedule(
                {
                    timedOut.set(true)
                    runCatching { statement.cancel() }
                },
                limits.timeoutSeconds * MILLIS + GRACE_MILLIS,
                TimeUnit.MILLISECONDS,
            )
        val started = System.nanoTime()
        return try {
            if (!execute()) {
                Outcome.Failure(GatewayError.DatabaseError("the statement returned no rows to read", null))
            } else {
                statement.resultSet.use { rows -> Values.read(rows, dialect, request, started) }
            }
        } catch (exception: SQLException) {
            if (timedOut.get() || dialect.isTimeout(exception)) {
                Outcome.Failure(GatewayError.Timeout(limits.timeoutSeconds))
            } else {
                throw exception
            }
        } finally {
            cancel.cancel(false)
        }
    }

    private fun <T> readOnly(
        name: ConnectionName,
        timeoutSeconds: Int,
        block: (Connection, Dialect, JdbcConnectionSettings) -> Outcome<T>,
    ): Outcome<T> {
        val settings =
            connections[name]
                ?: return Outcome.Failure(GatewayError.UnknownConnection(name.value, connections.keys.map { it.value }))
        val dialect = Dialects.of(settings.url)
        val jdbc =
            when (val opened = open(settings, dialect)) {
                is Outcome.Failure -> return opened
                is Outcome.Success -> opened.value
            }
        return jdbc.use {
            try {
                dialect.beginReadOnly(jdbc, timeoutSeconds)
                block(jdbc, dialect, settings)
            } catch (exception: SQLException) {
                Outcome.Failure(databaseError(exception))
            } finally {
                runCatching { jdbc.rollback() }
            }
        }
    }

    private fun open(
        settings: JdbcConnectionSettings,
        dialect: Dialect,
    ): Outcome<Connection> {
        val url = dialect.url(settings.url)
        val driver =
            drivers.driverFor(url)
                ?: return Outcome.Failure(
                    GatewayError.DatabaseError(
                        "no JDBC driver accepts ${JdbcUrl.redacted(settings.url)}; put the driver's JAR in drivers/",
                        null,
                    ),
                )
        // Drivers let the URL win over the properties, so a setting that keeps the connection safe cannot be there.
        dialect.properties().keys.firstOrNull { settings.url.sets(it) }?.let {
            return Outcome.Failure(
                GatewayError.InvalidRequest(
                    "the URL of this connection sets $it, which the gateway sets itself; remove it",
                ),
            )
        }
        val properties = Properties()
        dialect.defaults().filterKeys { !settings.url.sets(it) }.forEach { (key, value) ->
            properties.setProperty(key, value)
        }
        settings.properties
            .filterKeys { key -> dialect.properties().keys.none { it.equals(key, ignoreCase = true) } }
            .forEach { (key, value) -> properties.setProperty(key, value) }
        settings.user?.let { properties.setProperty("user", it) }
        settings.password?.let { reference ->
            when (val secret = secrets.resolve(reference)) {
                is Outcome.Failure -> return secret
                is Outcome.Success -> properties.setProperty("password", secret.value)
            }
        }
        dialect.properties().forEach { (key, value) -> properties.setProperty(key, value) }
        return try {
            driver.connect(url, properties)?.let { Outcome.Success(it) }
                ?: Outcome.Failure(GatewayError.DatabaseError("the driver did not accept the URL", null))
        } catch (exception: SQLException) {
            Outcome.Failure(
                GatewayError.DatabaseError("could not connect: ${clean(exception.message)}", exception.sqlState),
            )
        }
    }

    private fun String.sets(property: String) =
        Regex("[?&;]\\s*${Regex.escape(property)}\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(this)

    private fun databaseError(exception: SQLException) =
        GatewayError.DatabaseError(clean(exception.message), exception.sqlState)

    private companion object {
        const val METADATA_TIMEOUT_SECONDS = 30
        const val MILLIS = 1_000L
        const val GRACE_MILLIS = 500L
        const val MAX_FETCH_SIZE = 1_000
        const val MAX_MESSAGE_CHARS = 600
        const val MAX_MESSAGE_LINES = 4

        /** The engine's message, short and without any password it might quote. */
        fun clean(message: String?): String =
            JdbcUrl
                .redacted(
                    message
                        .orEmpty()
                        .lines()
                        .filter { it.isNotBlank() }
                        .take(MAX_MESSAGE_LINES)
                        .joinToString(" ")
                        .trim(),
                ).take(MAX_MESSAGE_CHARS)
                .ifEmpty { "unknown database error" }
    }
}
