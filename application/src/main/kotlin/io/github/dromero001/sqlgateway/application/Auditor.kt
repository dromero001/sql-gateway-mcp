package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.AuditLog
import io.github.dromero001.sqlgateway.application.port.Clock
import io.github.dromero001.sqlgateway.domain.AuditOutcome
import io.github.dromero001.sqlgateway.domain.AuditRecord
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable

/** What a call was: the tool, who asked, on which connection, and the statement if there was one. */
data class Call(
    val tool: String,
    val client: String,
    val connection: String?,
    val statement: String? = null,
    val parameterCount: Int = 0,
)

/** Writes one audit record per call, whatever its outcome. */
class Auditor(
    private val log: AuditLog,
    private val clock: Clock,
) {
    fun <T> record(
        call: Call,
        outcome: Outcome<T>,
    ): Outcome<T> {
        val table = (outcome as? Outcome.Success)?.value as? ResultTable
        val error = (outcome as? Outcome.Failure)?.error
        log.record(
            AuditRecord(
                time = clock.now(),
                client = call.client,
                tool = call.tool,
                connection = call.connection,
                statement = call.statement,
                parameterCount = call.parameterCount,
                outcome =
                    when (error) {
                        null -> AuditOutcome.OK
                        is GatewayError.NotAllowed -> AuditOutcome.REFUSED
                        else -> AuditOutcome.FAILED
                    },
                rowCount = table?.rows?.size,
                truncated = table?.truncated ?: false,
                elapsedMs = table?.elapsedMs,
                detail = error?.let { it::class.simpleName },
            ),
        )
        return outcome
    }
}
