package io.github.dromero001.sqlgateway.app

import io.github.dromero001.sqlgateway.app.demo.DemoDatabase
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.readLines

/**
 * The protocol test (DESIGN, Quality): the real server is started as its own process, exactly as an MCP client starts
 * it, and driven over its standard input and output with JSON-RPC messages written by hand.
 */
class StdioProtocolTest {
    private val folder = Files.createTempDirectory("sql-gateway-stdio")
    private val database = DemoDatabase.create(folder.resolve("bank.db"))
    private val config =
        folder.resolve("sql-gateway.toml").also {
            Files.writeString(
                it,
                """
                [connections.demo]
                url = "jdbc:sqlite:bank.db"
                max_rows = 5

                [[connections.demo.mask]]
                column = "*.iban"
                with = "keep-last-4"
                """.trimIndent(),
            )
        }
    private val process: Process =
        ProcessBuilder(
            ProcessHandle
                .current()
                .info()
                .command()
                .orElse("java"),
            "--enable-native-access=ALL-UNNAMED",
            "-cp",
            System.getProperty("java.class.path"),
            "io.github.dromero001.sqlgateway.app.MainKt",
            "--config",
            config.toString(),
        ).redirectError(folder.resolve("stderr.txt").toFile()).start()
    private val input = process.outputStream
    private val output = process.inputStream.bufferedReader()
    private val stdout = mutableListOf<String>()
    private var nextId = 0

    @AfterEach
    fun stop() {
        process.destroy()
    }

    private fun send(message: JsonObject) {
        input.write((message.toString() + "\n").toByteArray())
        input.flush()
    }

    private fun request(
        method: String,
        params: String = "{}",
    ): JsonObject {
        val id = ++nextId
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", Json.parseToJsonElement(params))
            },
        )
        while (true) {
            val line =
                output.readLine() ?: error("the server exited; stderr: ${folder.resolve("stderr.txt").readLines()}")
            stdout += line
            val message = Json.parseToJsonElement(line).jsonObject
            if (message["id"]?.jsonPrimitive?.int == id) return message
        }
    }

    private fun call(
        tool: String,
        arguments: String,
    ): JsonObject = request("tools/call", """{"name":"$tool","arguments":$arguments}""")["result"]!!.jsonObject

    private fun JsonObject.payload(): JsonObject =
        Json
            .parseToJsonElement(
                this["content"]!!
                    .jsonArray
                    .single()
                    .jsonObject["text"]!!
                    .jsonPrimitive.content,
            ).jsonObject

    private fun handshake() {
        request(
            "initialize",
            """{"protocolVersion":"2025-06-18","capabilities":{},""" +
                """"clientInfo":{"name":"protocol-test","version":"1"}}""",
        )["result"]!!
            .jsonObject["serverInfo"]!!
            .jsonObject["name"]!!
            .jsonPrimitive.content shouldBe "sql-gateway-mcp"
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            },
        )
    }

    @Test
    fun `a client starts the server, lists its tools, queries, is refused a write, and the server exits on EOF`() {
        handshake()

        request("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray shouldHaveSize 7

        val customers =
            call(
                "run_query",
                """{"connection":"demo","sql":"SELECT count(*) AS n FROM customers"}""",
            ).payload()
        customers["rows"]!!
            .jsonArray
            .single()
            .jsonArray
            .single()
            .jsonPrimitive.int shouldBeGreaterThan 100

        val accounts = call("sample_rows", """{"connection":"demo","table":"accounts"}""").payload()
        accounts["rowCount"]!!.jsonPrimitive.int shouldBe 5
        accounts["truncated"]!!.jsonPrimitive.boolean shouldBe true
        accounts["masked"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("iban")
        val iban = accounts["columns"]!!.jsonArray.indexOfFirst { it.jsonArray[0].jsonPrimitive.content == "iban" }
        accounts["rows"]!!.jsonArray.forEach { it.jsonArray[iban].jsonPrimitive.content shouldStartWith "****" }

        val refused = call("run_query", """{"connection":"demo","sql":"DELETE FROM transactions"}""")
        refused["isError"]!!.jsonPrimitive.boolean shouldBe true
        refused.payload()["error"]!!.jsonPrimitive.content shouldBe "NotAllowed"

        input.close()
        process.waitFor(20, TimeUnit.SECONDS) shouldBe true
        process.exitValue() shouldBe 0

        val audit = folder.resolve("sql-gateway-audit.jsonl").readLines()
        audit.map {
            Json
                .parseToJsonElement(it)
                .jsonObject["tool"]!!
                .jsonPrimitive.content
        } shouldBe
            listOf("run_query", "sample_rows", "run_query")
        audit.first() shouldContain """"client":"protocol-test""""
        Files.size(database) shouldBeGreaterThan 0L
    }

    @Test
    fun `standard output carries nothing but JSON-RPC, and warnings go to standard error`() {
        handshake()
        call("list_connections", "{}")
        input.close()
        process.waitFor(20, TimeUnit.SECONDS) shouldBe true

        output.readLines().forEach { stdout += it }
        stdout.forEach { line ->
            Json
                .parseToJsonElement(line)
                .jsonObject["jsonrpc"]!!
                .jsonPrimitive.content shouldBe
                "2.0"
        }
        folder.resolve("stderr.txt").readLines().joinToString("\n") shouldContain "can write"
    }

    @Test
    fun `a client that sends a request and closes its end at once still gets the answer, and the server exits`() {
        input.write(
            (
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",""" +
                    """"capabilities":{},"clientInfo":{"name":"hasty","version":"1"}}}""" + "\n"
            ).toByteArray(),
        )
        input.close()

        process.waitFor(20, TimeUnit.SECONDS) shouldBe true
        output.readLine() shouldContain "sql-gateway-mcp"
    }

    private infix fun Long.shouldBeGreaterThan(other: Long) = (this > other) shouldBe true
}
