package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier
import io.github.dromero001.sqlgateway.application.ConnectionDirectory
import io.github.dromero001.sqlgateway.application.UseCases
import io.github.dromero001.sqlgateway.application.fakes.FixedClock
import io.github.dromero001.sqlgateway.application.fakes.RecordingAuditLog
import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.ColumnPattern
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.LimitHit
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Mask
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.MaskingRule
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.ResultTableBuilder
import io.github.dromero001.sqlgateway.domain.WriteAccess
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * The behaviour every engine must show through the JDBC adapter: the same suite runs against H2 and SQLite locally
 * and against PostgreSQL, MySQL, MariaDB and SQL Server in containers in CI.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class JdbcContractTest {
    abstract val db: TestDatabase

    private val limits = Limits(timeoutSeconds = 10, maxRows = 100, maxCellChars = 200, maxResponseChars = 50_000)
    private val name = (ConnectionName.parse("test") as Outcome.Success).value
    private val gateway by lazy { db.gateway() }

    @BeforeAll
    fun buildFixture() {
        db.reset()
    }

    private fun request(
        sql: String,
        parameters: List<BindValue> = emptyList(),
        limits: Limits = this.limits,
    ) = QueryRequest(sql, parameters, limits) { columns, _ ->
        ResultTableBuilder(columns, columns.map { null }, Masker(ByteArray(32)), limits)
    }

    private fun query(
        sql: String,
        parameters: List<BindValue> = emptyList(),
        limits: Limits = this.limits,
    ): ResultTable =
        gateway.query(name, request(sql, parameters, limits)).let { outcome ->
            withClue("$sql -> $outcome") { outcome.shouldBeInstanceOf<Outcome.Success<ResultTable>>() }.value
        }

    @Test
    fun `the status names the engine, its version and how the transaction is kept read-only`() {
        val status =
            gateway.status(name).shouldBeInstanceOf<Outcome.Success<*>>().value as
                io.github.dromero001.sqlgateway.domain.ConnectionStatus
        status.product.shouldNotBeBlank()
        status.version.shouldNotBeBlank()
        status.readOnlyTransaction.shouldNotBeBlank()
    }

    @Test
    fun `an account that can write is reported as such`() {
        val status = (gateway.status(name) as Outcome.Success).value
        status.writeAccess
            .shouldBeInstanceOf<WriteAccess.CanWrite>()
            .reasons
            .shouldNotBeEmpty()
    }

    @Test
    fun `a read-only account is reported as read-only`() {
        val reader = db.reader ?: return
        val status = (db.gateway(reader).status(name) as Outcome.Success).value
        withClue(status) { status.writeAccess.shouldBeInstanceOf<WriteAccess.ReadOnly>() }
    }

    @Test
    fun `the read-only account can read the fixture through the gateway`() {
        val reader = db.reader ?: return
        val outcome = db.gateway(reader).query(name, request("SELECT name FROM customers ORDER BY id"))
        outcome
            .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
            .value.rows.size shouldBe 3
    }

    @Test
    fun `schemas include the fixture's and leave out the engine's own`() {
        val schemas = (gateway.schemas(name) as Outcome.Success).value.map { it.lowercase() }
        db.schema?.let { schemas shouldContain it.lowercase() }
        schemas.none { it == "information_schema" } shouldBe true
    }

    @Test
    fun `tables and views are listed with their type, optionally by pattern`() {
        val tables = (gateway.tables(name, db.schema, null) as Outcome.Success).value
        val byName = tables.associateBy { it.name.lowercase() }
        byName.keys shouldContainAll listOf("customers", "accounts", "customer_names")
        byName.getValue("customers").type.uppercase() shouldContain "TABLE"
        byName.getValue("customer_names").type.uppercase() shouldContain "VIEW"

        val matching = (gateway.tables(name, db.schema, "cust%") as Outcome.Success).value
        matching.map { it.name.lowercase() }.toSet() shouldBe setOf("customers", "customer_names")
    }

    @Test
    fun `a table is described with its columns, keys and indexes`() {
        val customers = (gateway.describe(name, db.schema, "customers") as Outcome.Success).value
        customers.columns.map { it.name.lowercase() } shouldBe listOf("id", "name", "email", "iban")
        customers.columns.first().nullable shouldBe false
        customers.columns[2].nullable shouldBe true
        customers.primaryKey.map { it.lowercase() } shouldBe listOf("id")
        customers.foreignKeysIn.map { it.fromTable.lowercase() to it.fromColumns.map(String::lowercase) } shouldBe
            listOf("accounts" to listOf("customer_id"))

        val accounts = (gateway.describe(name, db.schema, "accounts") as Outcome.Success).value
        accounts.foreignKeysOut
            .single()
            .toTable
            .lowercase() shouldBe "customers"
        accounts.indexes.map { it.name.lowercase() } shouldContain "idx_accounts_customer"
    }

    @Test
    fun `describing a table that does not exist says so and points to list_tables`() {
        gateway
            .describe(name, db.schema, "no_such_table")
            .shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.InvalidRequest>()
            .message shouldContain "list_tables"
    }

    @Test
    fun `the sample query is built by the server, quoted for the engine, and runs`() {
        val sql = (gateway.sampleStatement(name, db.schema, "customers") as Outcome.Success).value
        sql shouldStartWith "SELECT * FROM "
        query(sql).rows.size shouldBe 3
    }

    @Test
    fun `bind parameters are bound as values`() {
        val rows =
            query(
                "SELECT name FROM customers WHERE id = ? OR email = ? ORDER BY id",
                listOf(BindValue.Number("2"), BindValue.Text("ana@example.com")),
            ).rows
        rows shouldBe listOf(listOf("Ana Torres"), listOf("Luis Pardo"))
        query("SELECT name FROM customers WHERE email = ?", listOf(BindValue.Null)).rows shouldBe emptyList()
    }

    @Test
    fun `numbers are flagged as numbers and SQL NULL comes back as null`() {
        val table = query("SELECT id, email FROM customers WHERE id = 3")
        table.columns.map { it.numeric } shouldBe listOf(true, false)
        table.rows shouldBe listOf(listOf("3", null))
    }

    @Test
    fun `no more rows than the limit are read, and the result says so`() {
        val table = query("SELECT id FROM customers ORDER BY id", limits = limits.copy(maxRows = 2))
        table.rows shouldBe listOf(listOf("1"), listOf("2"))
        table.truncatedBy shouldBe setOf(LimitHit.MAX_ROWS)
    }

    @Test
    fun `a statement that outlives the timeout is stopped and reported as a timeout`() {
        val started = System.nanoTime()
        val outcome = gateway.query(name, request(db.slowQuery, limits = limits.copy(timeoutSeconds = 1)))
        withClue(outcome) { outcome.shouldBeInstanceOf<Outcome.Failure>().error shouldBe GatewayError.Timeout(1) }
        (System.nanoTime() - started) / 1_000_000 shouldBeLessThan 20_000
    }

    @Test
    fun `an error comes back with the engine's own message`() {
        val error =
            gateway
                .query(name, request("SELECT no_such_column FROM customers"))
                .shouldBeInstanceOf<Outcome.Failure>()
                .error
                .shouldBeInstanceOf<GatewayError.DatabaseError>()
        error.engineMessage.lowercase() shouldContain "no_such_column"
    }

    @Test
    fun `the plan of a query comes from the engine`() {
        val plan = gateway.explain(name, request("SELECT * FROM customers WHERE id = 1"))
        withClue(plan) {
            plan
                .shouldBeInstanceOf<Outcome.Success<ResultTable>>()
                .value.rows
                .shouldNotBeEmpty()
        }
    }

    @Test
    fun `masked columns stay masked however the query reaches them`() {
        val profile =
            ConnectionProfile(
                name = name,
                engine = db.engine,
                displayUrl = db.url,
                limits = limits,
                masking =
                    listOf(
                        MaskingRule(ColumnPattern(null, "customers", "email"), Mask.Hash),
                        MaskingRule(ColumnPattern(null, "*", "iban"), Mask.KeepLast(4)),
                    ),
            )
        val useCases =
            UseCases.create(
                directory = ConnectionDirectory(listOf(profile)),
                classifier = JSqlParserClassifier(),
                catalog = gateway,
                executor = gateway,
                audit = RecordingAuditLog(),
                clock = FixedClock(),
                masker = Masker(ByteArray(32) { 7 }),
            )
        val secrets =
            listOf("ana@example.com", "luis@example.com", "ES9121000418450200051332", "ES7921000813610123456789")
        val queries =
            listOf(
                "SELECT * FROM customers ORDER BY id",
                "SELECT email AS contact FROM customers",
                "SELECT upper(email) AS shouting FROM customers",
                "SELECT x FROM (SELECT email AS x FROM customers) s",
                "SELECT name FROM customers UNION SELECT email FROM customers",
                "SELECT c.name, c.iban FROM customers c ORDER BY c.id",
                "WITH e AS (SELECT email AS a FROM customers) SELECT a FROM e",
            )
        queries.forEach { sql ->
            val table =
                useCases.runQuery.execute("test", "test", sql, emptyList()).let { outcome ->
                    withClue("$sql -> $outcome") { outcome.shouldBeInstanceOf<Outcome.Success<ResultTable>>() }.value
                }
            withClue("$sql -> ${table.rows}") {
                table.rows.flatten().filterNotNull().none { cell ->
                    secrets.any { cell.contains(it, ignoreCase = true) }
                } shouldBe
                    true
            }
        }

        val names =
            (
                useCases.runQuery.execute(
                    "test",
                    "test",
                    "SELECT name FROM customers ORDER BY id",
                    emptyList(),
                ) as Outcome.Success
            ).value
        names.rows.first() shouldBe listOf("Ana Torres")
        names.maskedColumns shouldBe emptyList()
    }
}
