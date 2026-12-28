package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.domain.AuditOutcome
import io.github.dromero001.sqlgateway.domain.ColumnInfo
import io.github.dromero001.sqlgateway.domain.ConnectionStatus
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.github.dromero001.sqlgateway.domain.WriteAccess
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class MetadataTest {
    private val fixture =
        Fixture().apply {
            database.schemas += "crm"
            database.tables += TableSummary("public", "customers", "TABLE", estimatedRows = 2)
            database.tables += TableSummary("crm", "contacts", "VIEW")
            database.descriptions +=
                TableDescription("public", "customers", "TABLE", listOf(ColumnInfo("id", "int4", false)))
        }

    @Test
    fun `list_connections reports each connection with its live status and no credentials`() {
        val overview =
            fixture.useCases.listConnections
                .execute("claude")
                .shouldBeInstanceOf<Outcome.Success<List<ConnectionOverview>>>()
                .value
                .single()

        overview.name shouldBe "sales"
        overview.engine shouldBe "PostgreSQL"
        overview.url shouldBe "jdbc:postgresql://db/sales"
        overview.status shouldBe (fixture.database.status as Outcome.Success).value
        overview.warnings.shouldBeEmpty()
        fixture.audit.records
            .single()
            .tool shouldBe "list_connections"
    }

    @Test
    fun `an account that can write is reported as a warning`() {
        fixture.database.status =
            Outcome.Success(
                ConnectionStatus("FakeDB", "1", "rollback", WriteAccess.CanWrite(listOf("INSERT on customers"))),
            )

        val overview = (fixture.useCases.listConnections.execute("claude") as Outcome.Success).value.single()

        overview.warnings.single() shouldContain "can write"
        overview.warnings.single() shouldContain "INSERT on customers"
    }

    @Test
    fun `an account whose privileges could not be checked is reported as a warning too`() {
        fixture.database.status =
            Outcome.Success(ConnectionStatus("FakeDB", "1", "rollback", WriteAccess.Unknown("no privilege query")))

        val overview = (fixture.useCases.listConnections.execute("claude") as Outcome.Success).value.single()

        overview.warnings.single() shouldContain "could not check"
    }

    @Test
    fun `an unreachable database is reported, not hidden`() {
        fixture.database.status = Outcome.Failure(GatewayError.DatabaseError("Connection refused", "08001"))

        val overview = (fixture.useCases.listConnections.execute("claude") as Outcome.Success).value.single()

        overview.status shouldBe null
        overview.warnings.single() shouldContain "Connection refused"
    }

    @Test
    fun `schemas, tables and descriptions come from the catalog and are audited`() {
        (fixture.useCases.listSchemas.execute("claude", "sales") as Outcome.Success).value shouldBe
            listOf("public", "crm")
        (
            fixture.useCases.listTables.execute(
                "claude",
                "sales",
                "crm",
                null,
            ) as Outcome.Success
        ).value.map { it.name } shouldBe
            listOf("contacts")
        (fixture.useCases.listTables.execute("claude", "sales", null, "cust%") as Outcome.Success).value.map {
            it.name
        } shouldBe
            listOf("customers")
        (
            fixture.useCases.describeTable.execute(
                "claude",
                "sales",
                null,
                "customers",
            ) as Outcome.Success
        ).value.name shouldBe
            "customers"

        fixture.audit.records.map { it.tool } shouldBe
            listOf("list_schemas", "list_tables", "list_tables", "describe_table")
        fixture.audit.records
            .map { it.outcome }
            .toSet() shouldBe setOf(AuditOutcome.OK)
    }

    @Test
    fun `metadata calls on an unknown connection fail and are audited as failed`() {
        fixture.useCases.listSchemas
            .execute("claude", "hr")
            .shouldBeInstanceOf<Outcome.Failure>()
        fixture.useCases.describeTable
            .execute("claude", "sales", null, "nope")
            .shouldBeInstanceOf<Outcome.Failure>()

        fixture.audit.records.map { it.outcome } shouldBe listOf(AuditOutcome.FAILED, AuditOutcome.FAILED)
    }

    @Test
    fun `the audit log says which table or schema a metadata call asked about`() {
        fixture.useCases.listTables.execute("claude", "sales", "crm", "con%")
        fixture.useCases.describeTable.execute("claude", "sales", null, "customers")

        fixture.audit.records.map { it.target } shouldBe listOf("schema=crm pattern=con%", "table=customers")
    }

    @Test
    fun `a list of tables that would not fit in a response is refused with a way to narrow it`() {
        repeat(500) { fixture.database.tables += TableSummary("public", "table_$it", "TABLE") }

        fixture.useCases.listTables
            .execute("claude", "sales", null, null)
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.TooLarge>()
            .message shouldContain "pattern"
    }
}
