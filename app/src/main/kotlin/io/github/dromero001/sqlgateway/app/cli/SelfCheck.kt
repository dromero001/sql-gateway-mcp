package io.github.dromero001.sqlgateway.app.cli

import io.github.dromero001.sqlgateway.app.config.Configuration
import io.github.dromero001.sqlgateway.app.config.ConfigurationResult
import io.github.dromero001.sqlgateway.app.demo.DemoDatabase
import io.github.dromero001.sqlgateway.app.wiring.Wiring
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

/**
 * `--self-check`: checks an installed copy end to end without the user's configuration. It generates the demo
 * database, writes a configuration for it, and drives the real MCP server over a pair of pipes: handshake, tool list,
 * a query, a masked sample and a refused write. The release workflow runs it on every packaged application.
 */
internal class SelfCheck(
    private val out: PrintStream,
    private val version: String,
) {
    fun run(): Int {
        val problems =
            runCatching { check(Files.createTempDirectory("sql-gateway-self-check")) }
                .getOrElse { listOf("unexpected ${it::class.simpleName}: ${it.message}") }
        problems.forEach { out.println("  - $it") }
        out.println(
            "SQL Gateway $version self-check " + if (problems.isEmpty()) "passed" else "failed",
        )
        return if (problems.isEmpty()) 0 else 1
    }

    private fun check(folder: Path): List<String> {
        DemoDatabase.create(folder.resolve("bank.db"))
        val file = folder.resolve("sql-gateway.toml")
        Files.writeString(
            file,
            """
            [connections.demo]
            url = "jdbc:sqlite:bank.db"
            max_rows = 3

            [[connections.demo.mask]]
            column = "*.iban"
            with = "keep-last-4"
            """.trimIndent(),
        )
        val configuration =
            when (val result = Configuration.load(file)) {
                is ConfigurationResult.Invalid -> return result.errors
                is ConfigurationResult.Valid -> result.configuration
            }
        return Wiring.open(configuration) { null }.use { wiring -> converse(wiring) }
    }

    private fun converse(wiring: Wiring): List<String> {
        val toServer = PipedOutputStream()
        val serverInput = PipedInputStream(toServer, PIPE_SIZE)
        val serverOutput = PipedOutputStream()
        val fromServer = PipedInputStream(serverOutput, PIPE_SIZE).bufferedReader()
        val server = thread(isDaemon = true) { runBlocking { wiring.server(version).serve(serverInput, serverOutput) } }
        val rpc = Rpc(toServer, fromServer)
        val problems = mutableListOf<String>()

        fun expect(
            condition: Boolean,
            problem: String,
        ) {
            if (!condition) problems += problem
        }

        val hello =
            rpc.request(
                "initialize",
                """{"protocolVersion":"2025-06-18","capabilities":{},""" +
                    """"clientInfo":{"name":"self-check","version":"1"}}""",
            )
        expect(hello.contains("sql-gateway-mcp"), "the MCP handshake failed: $hello")
        rpc.send("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        expect(
            Regex(""""name":"""").findAll(rpc.request("tools/list")).count() >= TOOLS,
            "the seven tools are not all listed",
        )

        val count = rpc.tool("run_query", """{"connection":"demo","sql":"SELECT count(*) FROM customers"}""")
        val customers =
            count
                ?.get(
                    "rows",
                )?.jsonArray
                ?.firstOrNull()
                ?.jsonArray
                ?.firstOrNull()
                ?.jsonPrimitive
                ?.content
                ?.toIntOrNull()
        expect((customers ?: 0) > 0, "run_query did not count the demo customers: $count")

        val sample = rpc.tool("sample_rows", """{"connection":"demo","table":"accounts"}""")
        expect(
            sample?.get("masked")?.toString()?.contains("iban") == true,
            "sample_rows did not mask the IBANs: $sample",
        )

        val refused =
            rpc.request(
                "tools/call",
                """{"name":"run_query","arguments":{"connection":"demo","sql":"DELETE FROM accounts"}}""",
            )
        expect(refused.contains("NotAllowed"), "a DELETE was not refused: $refused")

        toServer.close()
        server.join(JOIN_MILLIS)
        return problems
    }

    /** The smallest JSON-RPC client: one request at a time, one JSON object per line. */
    private class Rpc(
        private val output: OutputStream,
        private val input: BufferedReader,
    ) {
        private var id = 0

        fun send(line: String) {
            output.write((line + "\n").toByteArray())
            output.flush()
        }

        fun request(
            method: String,
            params: String = "{}",
        ): String {
            val current = ++id
            send("""{"jsonrpc":"2.0","id":$current,"method":"$method","params":$params}""")
            while (true) {
                val line = input.readLine() ?: return "no answer"
                if (Json
                        .parseToJsonElement(line)
                        .jsonObject["id"]
                        ?.jsonPrimitive
                        ?.content == "$current"
                ) {
                    return line
                }
            }
        }

        /** Calls a tool and returns the JSON it answered with, or null if it failed. */
        fun tool(
            name: String,
            arguments: String,
        ): JsonObject? {
            val answer =
                Json
                    .parseToJsonElement(
                        request("tools/call", """{"name":"$name","arguments":$arguments}"""),
                    ).jsonObject
            val text =
                answer["result"]
                    ?.jsonObject
                    ?.get("content")
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("text")
            return text?.jsonPrimitive?.content?.let { Json.parseToJsonElement(it).jsonObject }
        }
    }

    private companion object {
        const val PIPE_SIZE = 1 shl 20
        const val TOOLS = 7
        const val JOIN_MILLIS = 5_000L
    }
}
