package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.AuditLog
import io.github.dromero001.sqlgateway.application.port.Clock
import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.application.port.QueryExecutor
import io.github.dromero001.sqlgateway.application.port.SqlClassifier
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.Outcome

/** The seven tools' use cases, wired to the same ports. */
data class UseCases(
    val listConnections: ListConnections,
    val listSchemas: ListSchemas,
    val listTables: ListTables,
    val describeTable: DescribeTable,
    val sampleRows: SampleRows,
    val runQuery: RunQuery,
    val explainQuery: ExplainQuery,
    private val auditor: Auditor,
) {
    /** Records a call that never reached its use case, because its arguments were not valid. */
    fun rejected(
        call: Call,
        error: GatewayError,
    ): Outcome<Nothing> = auditor.record(call, Outcome.Failure(error))

    companion object {
        fun create(
            directory: ConnectionDirectory,
            classifier: SqlClassifier,
            catalog: DatabaseCatalog,
            executor: QueryExecutor,
            audit: AuditLog,
            clock: Clock,
            masker: Masker,
        ): UseCases {
            val auditor = Auditor(audit, clock)
            val runner = StatementRunner(classifier, masker)
            return UseCases(
                listConnections = ListConnections(directory, catalog, auditor),
                listSchemas = ListSchemas(directory, catalog, auditor),
                listTables = ListTables(directory, catalog, auditor),
                describeTable = DescribeTable(directory, catalog, auditor),
                sampleRows = SampleRows(directory, catalog, runner, executor, auditor),
                runQuery = RunQuery(directory, runner, executor, auditor),
                explainQuery = ExplainQuery(directory, runner, executor, auditor),
                auditor = auditor,
            )
        }
    }
}
