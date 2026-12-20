package io.github.dromero001.sqlgateway.application.fakes

import io.github.dromero001.sqlgateway.application.port.AuditLog
import io.github.dromero001.sqlgateway.application.port.Clock
import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.application.port.QueryExecutor
import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.application.port.SqlClassifier
import io.github.dromero001.sqlgateway.domain.AuditRecord
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionStatus
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.WriteAccess
import java.time.Instant

/** A classifier that answers what it is told, and a plain query for anything else. */
class FakeClassifier : SqlClassifier {
    val answers = mutableMapOf<String, Classification>()
    val seen = mutableListOf<Pair<String, Engine>>()

    override fun classify(
        sql: String,
        engine: Engine,
    ): Classification {
        seen += sql to engine
        return answers[sql] ?: Classification.Parsed(StatementFacts(StatementKind.Query))
    }
}

/** A canned result: what the driver would report and the rows it would return. */
data class CannedResult(
    val columns: List<ResultColumn>,
    val sources: List<ReportedColumn>,
    val rows: List<List<String?>>,
)

/** A database in memory, playing both the catalog and the executor. */
class FakeDatabase :
    DatabaseCatalog,
    QueryExecutor {
    var status: Outcome<ConnectionStatus> =
        Outcome.Success(ConnectionStatus("FakeDB", "1.0", "read-only transaction", WriteAccess.ReadOnly("no grants")))
    val schemas = mutableListOf("public")
    val tables = mutableListOf<TableSummary>()
    val descriptions = mutableListOf<TableDescription>()
    val results = mutableMapOf<String, CannedResult>()
    val failures = mutableMapOf<String, GatewayError>()
    val queries = mutableListOf<QueryRequest>()
    val explained = mutableListOf<QueryRequest>()

    override fun status(connection: ConnectionName) = status

    override fun schemas(connection: ConnectionName): Outcome<List<String>> = Outcome.Success(schemas.toList())

    override fun tables(
        connection: ConnectionName,
        schema: String?,
        pattern: String?,
    ): Outcome<List<TableSummary>> =
        Outcome.Success(
            tables.filter {
                (schema == null || it.schema == schema) &&
                    (pattern == null || likeMatches(pattern, it.name))
            },
        )

    override fun describe(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<TableDescription> =
        descriptions.firstOrNull { it.name == table && (schema == null || it.schema == schema) }?.let {
            Outcome.Success(it)
        } ?: Outcome.Failure(GatewayError.InvalidRequest("no table $table"))

    override fun sampleStatement(
        connection: ConnectionName,
        schema: String?,
        table: String,
    ): Outcome<String> =
        if (tables.any { it.name == table }) {
            Outcome.Success("SELECT * FROM \"$table\"")
        } else {
            Outcome.Failure(GatewayError.InvalidRequest("no table $table"))
        }

    override fun query(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable> {
        queries += request
        return run(request)
    }

    override fun explain(
        connection: ConnectionName,
        request: QueryRequest,
    ): Outcome<ResultTable> {
        explained += request
        return run(request)
    }

    private fun run(request: QueryRequest): Outcome<ResultTable> {
        failures[request.sql]?.let { return Outcome.Failure(it) }
        val canned = results[request.sql] ?: CannedResult(emptyList(), emptyList(), emptyList())
        val builder = request.open(canned.columns, canned.sources)
        canned.rows.forEach { if (builder.acceptsMore()) builder.add(it) }
        return builder.build(elapsedMs = 3)
    }

    private fun likeMatches(
        pattern: String,
        name: String,
    ) = Regex(pattern.replace("%", ".*").replace("_", "."), RegexOption.IGNORE_CASE).matches(name)
}

class RecordingAuditLog : AuditLog {
    val records = mutableListOf<AuditRecord>()

    override fun record(record: AuditRecord) {
        records += record
    }
}

class FixedClock(
    var time: Instant = Instant.parse("2026-12-19T10:00:00Z"),
) : Clock {
    override fun now() = time
}
