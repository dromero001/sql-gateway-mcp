package io.github.dromero001.sqlgateway.adapters.mcp

import io.github.dromero001.sqlgateway.application.ConnectionDirectory
import io.github.dromero001.sqlgateway.application.UseCases
import io.github.dromero001.sqlgateway.application.fakes.CannedResult
import io.github.dromero001.sqlgateway.application.fakes.FakeClassifier
import io.github.dromero001.sqlgateway.application.fakes.FakeDatabase
import io.github.dromero001.sqlgateway.application.fakes.FixedClock
import io.github.dromero001.sqlgateway.application.fakes.RecordingAuditLog
import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.Classification
import io.github.dromero001.sqlgateway.domain.ColumnInfo
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.Engine
import io.github.dromero001.sqlgateway.domain.ForeignKey
import io.github.dromero001.sqlgateway.domain.IndexInfo
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ReportedColumn
import io.github.dromero001.sqlgateway.domain.ResultColumn
import io.github.dromero001.sqlgateway.domain.StatementFacts
import io.github.dromero001.sqlgateway.domain.StatementKind
import io.github.dromero001.sqlgateway.domain.TableDescription
import io.github.dromero001.sqlgateway.domain.TableSummary
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread

/** The MCP server driven in-process over a pair of pipes, with fakes behind the use cases. */
class McpServerTest {
    private val database =
        FakeDatabase().apply {
            tables += TableSummary("public", "customers", "TABLE", estimatedRows = 3)
            descriptions +=
                TableDescription(
                    schema = "public",
                    name = "customers",
                    type = "TABLE",
                    columns = listOf(ColumnInfo("id", "int4", false), ColumnInfo("email", "varchar(100)", true)),
                    primaryKey = listOf("id"),
                    foreignKeysIn =
                        listOf(
                            ForeignKey(
                                "fk",
                                "public",
                                "accounts",
                                listOf("customer_id"),
                                "public",
                                "customers",
                                listOf("id"),
                            ),
                        ),
                    indexes = listOf(IndexInfo("customers_pkey", listOf("id"), unique = true)),
                )
            results["SELECT id, email FROM customers"] =
                CannedResult(
                    columns = listOf(ResultColumn("id", "int4", numeric = true), ResultColumn("email", "varchar")),
                    sources = listOf(ReportedColumn("id", null, null, null), ReportedColumn("email", null, null, null)),
                    rows = listOf(listOf("1", "ana@example.com"), listOf("2", null)),
                )
        }
    private val classifier = FakeClassifier()
    private val audit = RecordingAuditLog()
    private val sales = (ConnectionName.parse("sales") as Outcome.Success).value
    private val useCases =
        UseCases.create(
            directory =
                ConnectionDirectory(
                    listOf(ConnectionProfile(sales, Engine.POSTGRESQL, "jdbc:postgresql://db/sales", Limits.DEFAULTS)),
                ),
            classifier = classifier,
            catalog = database,
            executor = database,
            audit = audit,
            clock = FixedClock(),
            masker = Masker(ByteArray(32)),
        )

    private val toServer = PipedOutputStream()
    private val serverInput = PipedInputStream(toServer, PIPE_SIZE)
    private val serverOutput = PipedOutputStream()
    private val fromServer = PipedInputStream(serverOutput, PIPE_SIZE)
    private val server =
        thread(isDaemon = true) {
            runBlocking {
                SqlGatewayServer(useCases, version = "1.0.0-test").serve(
                    serverInput.asSource().buffered(),
                    serverOutput.asSink().buffered(),
                )
            }
        }
    private val client = RpcClient(toServer, fromServer.bufferedReader())

    @AfterEach
    fun stop() {
        toServer.close()
        server.join(5_000)
    }

    private fun JsonObject.text(): String =
        this["content"]!!
            .jsonArray
            .single()
            .jsonObject["text"]!!
            .jsonPrimitive.content

    private fun JsonObject.json(): JsonObject = Json.parseToJsonElement(text()).jsonObject

    private fun JsonObject.isError(): Boolean = this["isError"]?.jsonPrimitive?.boolean ?: false

    @Test
    fun `the handshake names the server and says how to treat what it returns`() {
        val result = client.initialize()["result"]!!.jsonObject

        result["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content shouldBe "sql-gateway-mcp"
        result["serverInfo"]!!.jsonObject["version"]!!.jsonPrimitive.content shouldBe "1.0.0-test"
        result["capabilities"]!!.jsonObject.containsKey("tools") shouldBe true
        result["instructions"]!!.jsonPrimitive.content shouldContain "untrusted"
    }

    @Test
    fun `the seven tools are listed, all read-only, and the ones that return rows say their values are untrusted`() {
        client.initialize()
        val tools =
            client
                .request("tools/list")["result"]!!
                .jsonObject["tools"]!!
                .jsonArray
                .map { it.jsonObject }

        tools.map { it["name"]!!.jsonPrimitive.content } shouldContainExactlyInAnyOrder
            listOf(
                "list_connections",
                "list_schemas",
                "list_tables",
                "describe_table",
                "sample_rows",
                "run_query",
                "explain_query",
            )
        tools.forEach { tool ->
            tool["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean shouldBe true
            tool["annotations"]!!.jsonObject["destructiveHint"]!!.jsonPrimitive.boolean shouldBe false
        }
        tools
            .filter { it["name"]!!.jsonPrimitive.content in setOf("run_query", "sample_rows") }
            .forEach { it["description"]!!.jsonPrimitive.content shouldContain "untrusted" }
        val runQuery = tools.single { it["name"]!!.jsonPrimitive.content == "run_query" }
        runQuery["inputSchema"]!!.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe
            listOf("connection", "sql")
    }

    @Test
    fun `run_query returns a compact table, numbers as numbers and NULL as null`() {
        client.initialize()
        val result = client.call("run_query", """{"connection":"sales","sql":"SELECT id, email FROM customers"}""")

        result.isError() shouldBe false
        result.text() shouldBe
            """{"columns":[["id","int4"],["email","varchar"]],"rows":[[1,"ana@example.com"],[2,null]],""" +
            """"rowCount":2,"truncated":false,"elapsedMs":3}"""
    }

    @Test
    fun `bind parameters keep their JSON types`() {
        client.initialize()
        client.call(
            "run_query",
            """{"connection":"sales","sql":"SELECT 1","parameters":["ana",42,1.5,true,null]}""",
        )

        database.queries.single().parameters shouldBe
            listOf(
                BindValue.Text("ana"),
                BindValue.Number("42"),
                BindValue.Number("1.5"),
                BindValue.Bool(true),
                BindValue.Null,
            )
    }

    @Test
    fun `a truncated result says which limit cut it and how to narrow it`() {
        database.results["SELECT many"] =
            CannedResult(
                listOf(
                    ResultColumn("n", "int4", numeric = true),
                ),
                listOf(ReportedColumn("n", null, null, null)),
                List(300) {
                    listOf("$it")
                },
            )
        client.initialize()

        val json = client.call("run_query", """{"connection":"sales","sql":"SELECT many"}""").json()

        json["rowCount"]!!.jsonPrimitive.content shouldBe "200"
        json["truncated"]!!.jsonPrimitive.boolean shouldBe true
        json["truncatedBy"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("max_rows")
        json["hint"]!!.jsonPrimitive.content shouldContain "WHERE"
    }

    @Test
    fun `a refused statement is a tool error that names its kind and says why`() {
        classifier.answers["DELETE FROM customers"] =
            Classification.Parsed(StatementFacts(StatementKind.Other("DELETE")))
        client.initialize()

        val result = client.call("run_query", """{"connection":"sales","sql":"DELETE FROM customers"}""")

        result.isError() shouldBe true
        result.json()["error"]!!.jsonPrimitive.content shouldBe "NotAllowed"
        result.json()["message"]!!.jsonPrimitive.content shouldContain "DELETE"
    }

    @Test
    fun `a missing or mistyped argument is an InvalidRequest error`() {
        client.initialize()

        val missing = client.call("run_query", """{"connection":"sales"}""")
        missing.isError() shouldBe true
        missing.json()["error"]!!.jsonPrimitive.content shouldBe "InvalidRequest"
        missing.json()["message"]!!.jsonPrimitive.content shouldContain "sql"

        client
            .call("sample_rows", """{"connection":"sales","table":"customers","rows":"ten"}""")
            .json()["error"]!!
            .jsonPrimitive.content shouldBe "InvalidRequest"
        client
            .call("run_query", """{"connection":"sales","sql":"SELECT 1","parameters":[{"a":1}]}""")
            .json()["error"]!!
            .jsonPrimitive.content shouldBe "InvalidRequest"
    }

    @Test
    fun `an unknown connection lists the configured ones`() {
        client.initialize()

        val json = client.call("list_schemas", """{"connection":"hr"}""").json()

        json["error"]!!.jsonPrimitive.content shouldBe "UnknownConnection"
        json["message"]!!.jsonPrimitive.content shouldContain "sales"
    }

    @Test
    fun `list_connections shows name, engine, URL and the read-only status, and never a credential`() {
        client.initialize()

        val connection =
            client
                .call("list_connections")
                .json()["connections"]!!
                .jsonArray
                .single()
                .jsonObject

        connection["name"]!!.jsonPrimitive.content shouldBe "sales"
        connection["engine"]!!.jsonPrimitive.content shouldBe "PostgreSQL"
        connection["url"]!!.jsonPrimitive.content shouldBe "jdbc:postgresql://db/sales"
        connection["product"]!!.jsonPrimitive.content shouldBe "FakeDB 1.0"
        connection["readOnlyTransaction"]!!.jsonPrimitive.content shouldBe "read-only transaction"
        connection["account"]!!.jsonPrimitive.content shouldBe "read-only: no grants"
        connection["warnings"]!!.jsonArray.size shouldBe 0
    }

    @Test
    fun `the catalog tools answer in compact JSON`() {
        client.initialize()

        client.call("list_schemas", """{"connection":"sales"}""").text() shouldBe """{"schemas":["public"]}"""
        client.call("list_tables", """{"connection":"sales","schema":"public"}""").text() shouldBe
            """{"tables":[{"schema":"public","name":"customers","type":"TABLE","estimatedRows":3}]}"""
        client.call("describe_table", """{"connection":"sales","table":"customers"}""").text() shouldBe
            """{"schema":"public","name":"customers","type":"TABLE",""" +
            """"columns":[{"name":"id","type":"int4","nullable":false},""" +
            """{"name":"email","type":"varchar(100)","nullable":true}],"primaryKey":["id"],""" +
            """"referencedBy":[{"from":"public.accounts(customer_id)","to":"public.customers(id)"}],""" +
            """"indexes":[{"name":"customers_pkey","columns":["id"],"unique":true}]}"""
    }

    @Test
    fun `sample_rows and explain_query run through the use cases`() {
        client.initialize()

        client.call("sample_rows", """{"connection":"sales","table":"customers","rows":2}""").isError() shouldBe false
        database.queries
            .single()
            .limits.maxRows shouldBe 2
        client.call("explain_query", """{"connection":"sales","sql":"SELECT 1"}""").isError() shouldBe false
        database.explained.single().sql shouldBe "SELECT 1"
    }

    @Test
    fun `the audit log names the client from the handshake`() {
        client.initialize(clientName = "claude-code")
        client.call("list_schemas", """{"connection":"sales"}""")

        audit.records.single().client shouldBe "claude-code"
    }

    private companion object {
        const val PIPE_SIZE = 1 shl 20
    }

    @Test
    fun `a call with invalid arguments is audited too`() {
        client.initialize()

        client.call("run_query", """{"connection":"sales","sql":"SELECT 1","parameters":[{"a":1}]}""")

        val record = audit.records.single()
        record.tool shouldBe "run_query"
        record.connection shouldBe "sales"
        record.statement shouldBe "SELECT 1"
        record.detail shouldBe "InvalidRequest"
    }
}
