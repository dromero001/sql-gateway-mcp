package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.application.port.QueryExecutor
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.flatMap

/** `run_query`: one read-only statement, with bind parameters, capped and masked. */
class RunQuery(
    private val directory: ConnectionDirectory,
    private val runner: StatementRunner,
    private val executor: QueryExecutor,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
        sql: String,
        parameters: List<BindValue>,
    ): Outcome<ResultTable> =
        auditor.record(
            Call("run_query", client, connection, sql, parameters.size),
            directory.find(connection).flatMap { profile ->
                runner.prepare(profile, sql, parameters).flatMap { (_, request) ->
                    executor.query(profile.name, request)
                }
            },
        )
}

/** `sample_rows`: the first rows of a table, with the query built by the server, not by the model. */
class SampleRows(
    private val directory: ConnectionDirectory,
    private val catalog: DatabaseCatalog,
    private val runner: StatementRunner,
    private val executor: QueryExecutor,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
        schema: String?,
        table: String,
        rows: Int?,
    ): Outcome<ResultTable> {
        if (rows != null && rows < 1) {
            return auditor.record(
                Call("sample_rows", client, connection),
                Outcome.Failure(GatewayError.InvalidRequest("rows must be at least 1")),
            )
        }
        var statement: String? = null
        val outcome =
            directory.find(connection).flatMap { profile ->
                catalog.sampleStatement(profile.name, schema, table).flatMap { sql ->
                    statement = sql
                    val limits = profile.limits.copy(maxRows = minOf(rows ?: DEFAULT_ROWS, profile.limits.maxRows))
                    runner.prepare(profile, sql, emptyList(), limits).flatMap { (_, request) ->
                        executor.query(profile.name, request)
                    }
                }
            }
        return auditor.record(Call("sample_rows", client, connection, statement), outcome)
    }

    private companion object {
        const val DEFAULT_ROWS = 10
    }
}

/** `explain_query`: the engine's plan for a read-only statement. */
class ExplainQuery(
    private val directory: ConnectionDirectory,
    private val runner: StatementRunner,
    private val executor: QueryExecutor,
    private val auditor: Auditor,
) {
    fun execute(
        client: String,
        connection: String,
        sql: String,
        parameters: List<BindValue>,
    ): Outcome<ResultTable> =
        auditor.record(
            Call("explain_query", client, connection, sql, parameters.size),
            directory.find(connection).flatMap { profile ->
                runner.prepare(profile, sql, parameters, plan = true).flatMap { (facts, request) ->
                    if (facts.kind == StatementKind.ExplainOfQuery) {
                        Outcome.Failure(
                            GatewayError.InvalidRequest("explain_query adds EXPLAIN itself: pass the query itself"),
                        )
                    } else {
                        executor.explain(profile.name, request)
                    }
                }
            },
        )
}
