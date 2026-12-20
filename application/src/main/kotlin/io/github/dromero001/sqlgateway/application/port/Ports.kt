package io.github.dromero001.sqlgateway.application.port

import io.github.dromero001.sqlgateway.domain.AuditRecord
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionStatus
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.ResultTableBuilder
import io.github.dromero001.sqlgateway.domain.SecretReference
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import java.time.Instant

/** The first read-only layer's parser: it describes a statement; the domain's QueryPolicy judges it. */
fun interface SqlClassifier {
    fun classify(
        sql: String,
        engine: Engine,
    ): Classification
}

/** The metadata of a configured database. */
interface DatabaseCatalog {
    fun status(connection: ConnectionName): Outcome<ConnectionStatus>

    fun schemas(connection: ConnectionName): Outcome<List<String>>

    fun tables(
        connection: ConnectionName,
        schema: String?,
        pattern: String?,
    ): Outcome<List<TableSummary>>

    fun describe(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<TableDescription>

    /**
     * A `SELECT *` of an existing table, with its name quoted by the engine's dialect: the server builds this query,
     * not the model. Fails with InvalidRequest when there is no such table.
     */
    fun sampleStatement(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<String>
}

/**
 * Runs one statement in a read-only transaction that is always rolled back (the second layer), within [Limits], and
 * streams its rows into the [ResultTableBuilder] that [QueryRequest.open] returns for its columns.
 */
interface QueryExecutor {
    fun query(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable>

    fun explain(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable>
}

/** A statement to run, its bind parameters, its limits, and how to start a result once its columns are known. */
class QueryRequest(
    val sql: String,
    val parameters: List<BindValue>,
    val limits: Limits,
    val open: (columns: List<ResultColumn>, sources: List<ReportedColumn>) -> ResultTableBuilder,
)

/** Resolves a reference to a secret (ADR 5); the value never leaves the adapter that asked for it. */
fun interface SecretResolver {
    fun resolve(reference: SecretReference): Outcome<String>
}

/** The append-only record of every call. */
fun interface AuditLog {
    fun record(record: AuditRecord)
}

fun interface Clock {
    fun now(): Instant
}
