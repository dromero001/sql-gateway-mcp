package io.github.dromero001.sqlgateway.adapters.mcp

import io.github.dromero001.sqlgateway.domain.BindValue
import io.github.dromero001.sqlgateway.domain.GatewayError
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Thrown while reading arguments; turned into an InvalidRequest tool error, never a protocol error. */
internal class InvalidArguments(
    val error: GatewayError.InvalidRequest,
) : RuntimeException(error.message)

/** Typed access to a tool call's JSON arguments. */
internal class Arguments(
    private val json: JsonObject?,
) {
    fun string(name: String): String = optionalString(name) ?: invalid("'$name' is required and must be a string")

    fun optionalString(name: String): String? =
        when (val value = json?.get(name)) {
            null, JsonNull -> null
            is JsonPrimitive -> if (value.isString) value.content else invalid("'$name' must be a string")
            else -> invalid("'$name' must be a string")
        }

    fun optionalInt(name: String): Int? =
        when (val value = json?.get(name)) {
            null, JsonNull -> {
                null
            }

            is JsonPrimitive -> {
                if (value.isString) {
                    invalid("'$name' must be a whole number")
                } else {
                    value.intOrNull
                        ?: invalid("'$name' must be a whole number")
                }
            }

            else -> {
                invalid("'$name' must be a whole number")
            }
        }

    /** Bind parameters: strings, numbers, booleans and null, in order. */
    fun parameters(name: String): List<BindValue> =
        when (val value = json?.get(name)) {
            null, JsonNull -> emptyList()
            is JsonArray -> value.mapIndexed { index, element -> bindValue(element, "$name[$index]") }
            else -> invalid("'$name' must be an array of strings, numbers, booleans or nulls")
        }

    private fun bindValue(
        element: JsonElement,
        where: String,
    ): BindValue =
        when {
            element == JsonNull -> BindValue.Null
            element !is JsonPrimitive -> invalid("$where must be a string, a number, a boolean or null")
            element.isString -> BindValue.Text(element.content)
            element.booleanOrNull != null -> BindValue.Bool(element.booleanOrNull!!)
            element.content.toBigDecimalOrNull() != null -> BindValue.Number(element.content)
            else -> invalid("$where must be a string, a number, a boolean or null")
        }

    private fun invalid(reason: String): Nothing = throw InvalidArguments(GatewayError.InvalidRequest(reason))
}
