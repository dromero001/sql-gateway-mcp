package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.application.port.QueryExecutor
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.LimitHit
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.flatMap
import io.github.dromero001.sqlgateway.domain.map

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
        ) {
            directory.find(connection).flatMap { profile ->
                runner.prepare(profile, sql, parameters).flatMap { prepared ->
                    prepared.run { executor.query(profile.name, it) }
                }
            }
        }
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
        val call =
            Call("sample_rows", client, connection, target = Call.target("schema" to schema, "table" to table))
        return auditor.record(call, { statement }) {
            directory.find(connection).flatMap { profile ->
                catalog.sampleStatement(profile.name, schema, table).flatMap { sql ->
                    statement = sql
                    val asked = rows ?: DEFAULT_ROWS
                    val limits = profile.limits.copy(maxRows = minOf(asked, profile.limits.maxRows))
                    runner
                        .prepare(profile, sql, emptyList(), limits)
                        .flatMap { prepared -> prepared.run { executor.query(profile.name, it) } }
                        // The rows asked for are the whole answer: a sample is not a truncated result.
                        .map {
                            if (asked >
                                limits.maxRows
                            ) {
                                it
                            } else {
                                it.copy(truncatedBy = it.truncatedBy - LimitHit.MAX_ROWS)
                            }
                        }
                }
            }
        }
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
        ) {
            directory.find(connection).flatMap { profile ->
                runner.prepare(profile, sql, parameters, plan = true).flatMap { prepared ->
                    if (prepared.facts.kind == StatementKind.ExplainOfQuery) {
                        Outcome.Failure(
                            GatewayError.InvalidRequest("explain_query adds EXPLAIN itself: pass the query itself"),
                        )
                    } else {
                        prepared.run { executor.explain(profile.name, it) }
                    }
                }
            }
        }
}
