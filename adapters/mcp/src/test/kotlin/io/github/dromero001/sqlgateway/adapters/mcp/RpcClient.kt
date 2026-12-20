package io.github.dromero001.sqlgateway.adapters.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * A bare JSON-RPC client over a pair of streams, as an MCP client speaks to a stdio server: one JSON object per line.
 * It writes requests by hand, so the tests see the protocol exactly as it goes over the wire.
 */
class RpcClient(
    private val toServer: OutputStream,
    private val fromServer: BufferedReader,
) {
    private val ids = AtomicInteger()

    fun request(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
    ): JsonObject {
        val id = ids.incrementAndGet()
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            },
        )
        while (true) {
            val line = fromServer.readLine() ?: error("the server closed its output while waiting for answer $id")
            val message = Json.parseToJsonElement(line).jsonObject
            if (message["id"]?.jsonPrimitive?.int == id) return message
        }
    }

    fun notify(method: String) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
            },
        )
    }

    /** The MCP handshake: initialize, then the initialized notification. Returns the initialize result. */
    fun initialize(clientName: String = "test-client"): JsonObject {
        val result =
            request(
                "initialize",
                Json
                    .parseToJsonElement(
                        """{"protocolVersion":"2025-06-18","capabilities":{},""" +
                            """"clientInfo":{"name":"$clientName","version":"1.0"}}""",
                    ).jsonObject,
            )
        notify("notifications/initialized")
        return result
    }

    /** Calls a tool and returns its result object (content, isError). */
    fun call(
        tool: String,
        arguments: String = "{}",
    ): JsonObject {
        val params =
            buildJsonObject {
                put("name", tool)
                put("arguments", Json.parseToJsonElement(arguments))
            }
        val answer = request("tools/call", params)
        return answer["result"]?.jsonObject ?: error("no result: $answer")
    }

    private fun send(message: JsonElement) {
        toServer.write((message.toString() + "\n").toByteArray())
        toServer.flush()
    }
}
