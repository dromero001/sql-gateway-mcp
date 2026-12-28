package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.fakes.CannedResult
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class SampleRowsTest {
    private val fixture = Fixture().apply { database.tables += TableSummary("public", "customers", "TABLE") }

    @Test
    fun `the server builds the query itself and runs it through the same checks as any query`() {
        fixture.useCases.sampleRows.execute("claude", "sales", "public", "customers", rows = 5)

        val request = fixture.database.queries.single()
        request.sql shouldBe "SELECT * FROM \"customers\""
        request.limits.maxRows shouldBe 5
        fixture.classifier.seen
            .single()
            .first shouldBe "SELECT * FROM \"customers\""
        fixture.audit.records
            .single()
            .tool shouldBe "sample_rows"
    }

    @Test
    fun `without a row count it samples ten rows, and never more than the connection allows`() {
        fixture.useCases.sampleRows.execute("claude", "sales", null, "customers", rows = null)
        fixture.useCases.sampleRows.execute("claude", "sales", null, "customers", rows = 1_000)

        fixture.database.queries.map { it.limits.maxRows } shouldBe listOf(10, 50)
    }

    @Test
    fun `a row count below one is an invalid request`() {
        fixture.useCases.sampleRows
            .execute("claude", "sales", null, "customers", rows = 0)
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.InvalidRequest>()
    }

    @Test
    fun `a table that does not exist fails without running anything`() {
        fixture.useCases.sampleRows
            .execute("claude", "sales", null, "nope", rows = 5)
            .shouldBeInstanceOf<Outcome.Failure>()
        fixture.database.queries.shouldBeEmpty()
    }

    @Test
    fun `a sample with all the rows asked for is complete, and one cut by the connection's limit is not`() {
        fixture.database.results["SELECT * FROM \"customers\""] =
            CannedResult(
                listOf(ResultColumn("id", "int4")),
                listOf(ReportedColumn("id", null, "customers", "id")),
                List(80) { listOf("$it") },
            )

        fun sample(rows: Int) =
            (fixture.useCases.sampleRows.execute("claude", "sales", null, "customers", rows) as Outcome.Success).value

        sample(3).let { it.rows.size to it.truncated } shouldBe (3 to false)
        sample(1_000).let { it.rows.size to it.truncated } shouldBe (50 to true)
    }
}
