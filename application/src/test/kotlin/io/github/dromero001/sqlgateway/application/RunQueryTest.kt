package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.application.fakes.CannedResult
import io.github.dromero001.sqlgateway.domain.AuditOutcome
import io.github.dromero001.sqlgateway.domain.AuditRecord
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ColumnPattern
import io.github.dromero001.sqlgateway.domain.ColumnRef
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.LimitHit
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.OutputItem
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.TableRef
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class RunQueryTest {
    private val customers =
        CannedResult(
            columns = listOf(ResultColumn("id", "int4", numeric = true), ResultColumn("email", "text")),
            sources =
                listOf(
                    ReportedColumn("id", "public", "customers", "id"),
                    ReportedColumn("email", "public", "customers", "email"),
                ),
            rows = listOf(listOf("1", "ana@example.com"), listOf("2", "luis@example.com")),
        )
    private val sql = "SELECT id, email FROM customers"

    @Test
    fun `an allowed query runs within the connection's limits and comes back as a table`() {
        val fixture = Fixture()
        fixture.database.results[sql] = customers

        val table =
            fixture.useCases.runQuery
                .execute("claude", "sales", sql, emptyList())
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value

        table.rows shouldBe customers.rows
        fixture.database.queries
            .single()
            .limits shouldBe fixture.profile.limits
        fixture.classifier.seen.single() shouldBe (sql to Engine.POSTGRESQL)
    }

    @Test
    fun `a refused statement never reaches the database, and the refusal says why`() {
        val fixture = Fixture()
        fixture.classifier.answers["DELETE FROM customers"] =
            Classification.Parsed(StatementFacts(StatementKind.Other("DELETE")))

        val error =
            fixture.useCases.runQuery
                .execute("claude", "sales", "DELETE FROM customers", emptyList())
                .shouldBeInstanceOf<Outcome.Failure>()
                .error

        error.shouldBeInstanceOf<GatewayError.NotAllowed>().reason shouldContain "DELETE"
        fixture.database.queries.shouldBeEmpty()
        fixture.audit.records
            .single()
            .outcome shouldBe AuditOutcome.REFUSED
    }

    @Test
    fun `an unknown connection fails before anything is classified`() {
        val fixture = Fixture()

        fixture.useCases.runQuery
            .execute("claude", "hr", sql, emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.UnknownConnection>()
        fixture.classifier.seen.shouldBeEmpty()
        fixture.audit.records
            .single()
            .outcome shouldBe AuditOutcome.FAILED
    }

    @Test
    fun `bind parameters reach the database as values, and the audit log records only how many there were`() {
        val fixture = Fixture()
        val parameters = listOf(BindValue.Text("ana@example.com"), BindValue.Number("2"))

        fixture.useCases.runQuery.execute("claude", "sales", sql, parameters)

        fixture.database.queries
            .single()
            .parameters shouldBe parameters
        fixture.audit.records.single() shouldBe
            AuditRecord(
                time = fixture.clock.time,
                client = "claude",
                tool = "run_query",
                connection = "sales",
                statement = sql,
                parameterCount = 2,
                outcome = AuditOutcome.OK,
                rowCount = 0,
                truncated = false,
                elapsedMs = 3,
            )
    }

    @Test
    fun `columns covered by the connection's masking rules come back masked`() {
        val fixture = Fixture(masking = listOf(MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Redact)))
        fixture.database.results[sql] = customers
        fixture.classifier.answers[sql] =
            Classification.Parsed(
                StatementFacts(
                    kind = StatementKind.Query,
                    tables = listOf(TableRef("public", "customers")),
                    columns = setOf(ColumnRef(null, "id"), ColumnRef(null, "email")),
                    outputs =
                        listOf(
                            OutputItem.Column(ColumnRef(null, "id")),
                            OutputItem.Column(ColumnRef(null, "email")),
                        ),
                ),
            )

        val table =
            fixture.useCases.runQuery
                .execute("claude", "sales", sql, emptyList())
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value

        table.rows shouldBe listOf(listOf("1", "[masked]"), listOf("2", "[masked]"))
        table.maskedColumns shouldBe listOf("email")
    }

    @Test
    fun `a truncated result is audited as truncated`() {
        val fixture = Fixture(limits = Fixture().profile.limits.copy(maxRows = 1))
        fixture.database.results[sql] = customers

        val table =
            fixture.useCases.runQuery
                .execute("claude", "sales", sql, emptyList())
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value

        table.truncatedBy shouldBe setOf(LimitHit.MAX_ROWS)
        fixture.audit.records
            .single()
            .truncated shouldBe true
        fixture.audit.records
            .single()
            .rowCount shouldBe 1
    }

    @Test
    fun `a database error comes back with the engine's message and is audited as failed`() {
        val fixture = Fixture()
        fixture.database.failures[sql] = GatewayError.DatabaseError("column \"emial\" does not exist", "42703")

        fixture.useCases.runQuery
            .execute("claude", "sales", sql, emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error shouldBe GatewayError.DatabaseError("column \"emial\" does not exist", "42703")
        fixture.audit.records
            .single()
            .outcome shouldBe AuditOutcome.FAILED
        fixture.audit.records
            .single()
            .detail shouldBe "DatabaseError"
    }

    @Test
    fun `the engine's message is withheld when the statement reads a masked column, whose value it could quote`() {
        val fixture = Fixture(masking = listOf(MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Redact)))
        fixture.classifier.answers[sql] =
            Classification.Parsed(
                StatementFacts(
                    kind = StatementKind.Query,
                    tables = listOf(TableRef(null, "customers")),
                    columns = setOf(ColumnRef(null, "email")),
                ),
            )
        fixture.database.failures[sql] = GatewayError.DatabaseError("invalid input: \"ana@example.com\"", "22P02")

        val error =
            fixture.useCases.runQuery
                .execute("claude", "sales", sql, emptyList())
                .shouldBeInstanceOf<Outcome.Failure>()
                .error

        error.message shouldContain "withheld"
        error.message shouldContain "22P02"
        error.message shouldNotContain "ana@"
    }

    @Test
    fun `an empty statement is an invalid request`() {
        Fixture()
            .useCases.runQuery
            .execute("claude", "sales", "   ", emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.InvalidRequest>()
    }

    @Test
    fun `an EXPLAIN sent through run_query is not masked either`() {
        val explain = "EXPLAIN SELECT email FROM customers"
        val fixture = Fixture(masking = listOf(MaskingRule(ColumnPattern(null, "*", "*"), Mask.Redact)))
        fixture.classifier.answers[explain] =
            Classification.Parsed(
                StatementFacts(StatementKind.ExplainOfQuery, columns = setOf(ColumnRef(null, "email"))),
            )
        fixture.database.results[explain] =
            CannedResult(
                columns = listOf(ResultColumn("QUERY PLAN", "text")),
                sources = listOf(ReportedColumn("QUERY PLAN", null, null, null)),
                rows = listOf(listOf("Seq Scan on customers")),
            )

        val plan =
            fixture.useCases.runQuery
                .execute("claude", "sales", explain, emptyList())
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value

        plan.rows shouldBe listOf(listOf("Seq Scan on customers"))
    }

    @Test
    fun `a call that breaks inside is still answered and audited`() {
        val fixture = Fixture(masking = listOf(MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Redact)))
        // One reported source for two columns: the result builder refuses it with an exception.
        fixture.database.results[sql] = customers.copy(sources = customers.sources.take(1))

        fixture.useCases.runQuery
            .execute("claude", "sales", sql, emptyList())
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.Internal>()
        fixture.audit.records
            .single()
            .detail shouldBe "Internal"
    }
}
