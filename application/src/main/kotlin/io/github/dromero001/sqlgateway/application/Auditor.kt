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
    val target: String? = null,
) {
    companion object {
        /** The arguments of a call that has no statement, without the ones left out. */
        fun target(vararg arguments: Pair<String, String?>): String? =
            arguments.filter { it.second != null }.joinToString(" ") { "${it.first}=${it.second}" }.ifEmpty { null }
    }
}

/** Writes one audit record per call, whatever its outcome: a call that breaks is on the record too. */
class Auditor(
    private val log: AuditLog,
    private val clock: Clock,
) {
    /** Runs [work] and records it; [statement] is asked afterwards, for calls whose statement the server builds. */
    @Suppress("TooGenericExceptionCaught")
    fun <T> record(
        call: Call,
        statement: () -> String? = { call.statement },
        work: () -> Outcome<T>,
    ): Outcome<T> {
        val outcome =
            try {
                work()
            } catch (broken: Exception) {
                Outcome.Failure(GatewayError.Internal(broken.javaClass.simpleName))
            } catch (broken: StackOverflowError) {
                Outcome.Failure(GatewayError.Internal(broken.javaClass.simpleName))
            } catch (broken: OutOfMemoryError) {
                Outcome.Failure(GatewayError.Internal(broken.javaClass.simpleName))
            }
        return record(call.copy(statement = statement()), outcome)
    }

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
                target = call.target,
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
