package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.application.port.SqlClassifier
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.MaskingPolicy
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.QueryPolicy
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.ResultTableBuilder
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.Verdict

/** A statement that may run, and whether it reads a masked column. */
data class PreparedQuery(
    val facts: StatementFacts,
    val request: QueryRequest,
    private val readsMasked: Boolean,
) {
    /** Runs it; the engine's error loses its message when that could quote a masked value. */
    fun run(execute: (QueryRequest) -> Outcome<ResultTable>): Outcome<ResultTable> {
        val outcome = execute(request)
        val error = (outcome as? Outcome.Failure)?.error
        return if (readsMasked && error is GatewayError.DatabaseError) {
            Outcome.Failure(error.withoutData())
        } else {
            outcome
        }
    }
}

/** Classifies and judges a statement, then prepares its request: the path every statement takes. */
class StatementRunner(
    private val classifier: SqlClassifier,
    private val masker: Masker,
) {
    fun prepare(
        profile: ConnectionProfile,
        sql: String,
        parameters: List<BindValue>,
        limits: Limits = profile.limits,
        plan: Boolean = false,
    ): Outcome<PreparedQuery> {
        if (sql.isBlank()) return Outcome.Failure(GatewayError.InvalidRequest("the statement is empty"))
        return when (val verdict = QueryPolicy.judge(classifier.classify(sql, profile.engine), profile.engine)) {
            is Verdict.Refused -> {
                Outcome.Failure(GatewayError.NotAllowed(verdict.reason))
            }

            is Verdict.Allowed -> {
                // A plan describes the query and holds no row of data, so it is never masked.
                val rules = if (plan || verdict.facts.kind != StatementKind.Query) emptyList() else profile.masking
                val masking = MaskingPolicy(rules)
                val request =
                    QueryRequest(sql, parameters, limits) { columns, sources ->
                        ResultTableBuilder(columns, masking.decide(verdict.facts, sources), masker, limits)
                    }
                Outcome.Success(PreparedQuery(verdict.facts, request, readsMasked = masking.readsMasked(verdict.facts)))
            }
        }
    }
}
