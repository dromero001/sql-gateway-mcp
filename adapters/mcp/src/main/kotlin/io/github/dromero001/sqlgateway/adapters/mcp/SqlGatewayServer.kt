package io.github.dromero001.sqlgateway.adapters.mcp

import io.github.dromero001.sqlgateway.application.Call
import io.github.dromero001.sqlgateway.application.UseCases
import io.github.dromero001.sqlgateway.domain.Outcome
import io.modelcontextprotocol.kotlin.sdk.server.ClientConnection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.InputStream
import java.io.OutputStream

/**
 * The driving adapter: an MCP server (official Kotlin SDK) whose seven tools call the use cases. Every tool is
 * read-only and closed-world: it reaches only the configured connections. A failed call is a tool result with
 * `isError` and a typed error, so the model can correct itself; it is never a protocol error.
 */
class SqlGatewayServer(
    private val useCases: UseCases,
    private val version: String,
) {
    private val started = CompletableDeferred<ServerSession>()

    fun build(): Server {
        val server =
            Server(
                Implementation(name = NAME, version = version, title = "SQL Gateway"),
                ServerOptions(ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
                Tools.INSTRUCTIONS,
            )
        Tools.all.forEach { tool ->
            server.addTool(
                name = tool.name,
                description = tool.description,
                inputSchema = tool.schema,
                title = tool.title,
                toolAnnotations =
                    ToolAnnotations(
                        title = tool.title,
                        readOnlyHint = true,
                        destructiveHint = false,
                        idempotentHint = true,
                        openWorldHint = false,
                    ),
            ) { request -> call(server, tool.name, request) }
        }
        return server
    }

    /** Serves one client over standard streams (System.in and System.out for a real client) until it closes them. */
    suspend fun serve(
        input: InputStream,
        output: OutputStream,
    ) = serve(input.asSource().buffered(), output.asSink().buffered())

    /** Serves one client over a pair of streams until it closes them. */
    suspend fun serve(
        input: Source,
        output: Sink,
    ) {
        val server = build()
        val closed = CompletableDeferred<Unit>()
        val transport = StdioServerTransport(input, output)
        // Registered before the session starts reading, so that an input that ends at once is not missed.
        transport.onClose { closed.complete(Unit) }
        started.complete(server.createSession(transport))
        closed.await()
    }

    private suspend fun ClientConnection.call(
        server: Server,
        tool: String,
        request: CallToolRequest,
    ): CallToolResult {
        // The SDK registers a session only once its transport is running, so a first call can come before that.
        val session = server.sessions[sessionId] ?: withTimeoutOrNull(SESSION_WAIT_MILLIS) { started.await() }
        val client = session?.clientVersion?.name ?: "unknown client"
        val arguments = Arguments(request.arguments)
        val outcome: Outcome<JsonObject> =
            try {
                withContext(Dispatchers.IO) { dispatch(client, tool, arguments) }
            } catch (invalid: InvalidArguments) {
                val connection = (request.arguments?.get("connection") as? JsonPrimitive)?.contentOrNull
                val sql = (request.arguments?.get("sql") as? JsonPrimitive)?.contentOrNull
                useCases.rejected(Call(tool, client, connection, sql), invalid.error)
            }
        return when (outcome) {
            is Outcome.Success -> {
                CallToolResult(content = listOf(TextContent(outcome.value.toString())))
            }

            is Outcome.Failure -> {
                CallToolResult(content = listOf(TextContent(Formats.error(outcome.error).toString())), isError = true)
            }
        }
    }

    private fun dispatch(
        client: String,
        tool: String,
        arguments: Arguments,
    ): Outcome<JsonObject> =
        when (tool) {
            Tools.LIST_CONNECTIONS -> {
                useCases.listConnections.execute(client).json(Formats::connections)
            }

            Tools.LIST_SCHEMAS -> {
                useCases.listSchemas.execute(client, arguments.string("connection")).json(Formats::schemas)
            }

            Tools.LIST_TABLES -> {
                useCases.listTables
                    .execute(
                        client,
                        arguments.string("connection"),
                        arguments.optionalString("schema"),
                        arguments.optionalString("pattern"),
                    ).json(Formats::tables)
            }

            Tools.DESCRIBE_TABLE -> {
                useCases.describeTable
                    .execute(
                        client,
                        arguments.string("connection"),
                        arguments.optionalString("schema"),
                        arguments.string("table"),
                    ).json(Formats::description)
            }

            Tools.SAMPLE_ROWS -> {
                useCases.sampleRows
                    .execute(
                        client,
                        arguments.string("connection"),
                        arguments.optionalString("schema"),
                        arguments.string("table"),
                        arguments.optionalInt("rows"),
                    ).json(Formats::table)
            }

            Tools.RUN_QUERY -> {
                useCases.runQuery
                    .execute(
                        client,
                        arguments.string("connection"),
                        arguments.string("sql"),
                        arguments.parameters("parameters"),
                    ).json(Formats::table)
            }

            Tools.EXPLAIN_QUERY -> {
                useCases.explainQuery
                    .execute(
                        client,
                        arguments.string("connection"),
                        arguments.string("sql"),
                        arguments.parameters("parameters"),
                    ).json(Formats::table)
            }

            else -> {
                error("no handler for tool $tool")
            }
        }

    private inline fun <T> Outcome<T>.json(format: (T) -> JsonObject): Outcome<JsonObject> =
        when (this) {
            is Outcome.Success -> Outcome.Success(format(value))
            is Outcome.Failure -> this
        }

    companion object {
        const val NAME = "sql-gateway-mcp"
        private const val SESSION_WAIT_MILLIS = 5_000L
    }
}
