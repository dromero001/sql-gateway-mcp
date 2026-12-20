package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.fakes.CannedResult
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ColumnPattern
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class ExplainQueryTest {
    private val fixture = Fixture()

    @Test
    fun `the plan of an allowed query is asked from the engine`() {
        fixture.useCases.explainQuery
            .execute("claude", "sales", "SELECT 1", emptyList())
            .shouldBeInstanceOf<Outcome.Success<*>>()

        fixture.database.explained
            .single()
            .sql shouldBe "SELECT 1"
        fixture.database.queries.shouldBeEmpty()
        fixture.audit.records
            .single()
            .tool shouldBe "explain_query"
    }

    @Test
    fun `a statement that may not run may not be explained either`() {
        fixture.classifier.answers["DROP TABLE t"] = Classification.Parsed(StatementFacts(StatementKind.Other("DROP")))

        fixture.useCases.explainQuery
            .execute("claude", "sales", "DROP TABLE t", emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.NotAllowed>()
        fixture.database.explained.shouldBeEmpty()
    }

    @Test
    fun `an EXPLAIN statement is refused here, with a pointer to pass the query itself`() {
        fixture.classifier.answers["EXPLAIN SELECT 1"] =
            Classification.Parsed(StatementFacts(StatementKind.ExplainOfQuery))

        fixture.useCases.explainQuery
            .execute("claude", "sales", "EXPLAIN SELECT 1", emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .message shouldContain "the query itself"
    }

    @Test
    fun `a plan is never masked, since it describes the query and holds no row of data`() {
        val masked =
            Fixture(
                masking =
                    listOf(
                        MaskingRule(
                            ColumnPattern(null, "*", "*"),
                            Mask.Redact,
                        ),
                    ),
            )
        masked.classifier.answers["SELECT email FROM customers"] =
            Classification.Parsed(
                StatementFacts(
                    kind = StatementKind.Query,
                    columns = setOf(ColumnRef(null, "email")),
                ),
            )
        masked.database.results["SELECT email FROM customers"] =
            CannedResult(
                columns = listOf(ResultColumn("QUERY PLAN", "text")),
                sources = listOf(ReportedColumn("QUERY PLAN", null, null, null)),
                rows = listOf(listOf("Seq Scan on customers")),
            )

        val plan =
            masked.useCases.explainQuery
                .execute("claude", "sales", "SELECT email FROM customers", emptyList())
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value

        plan.rows shouldBe listOf(listOf("Seq Scan on customers"))
    }
}
