package io.github.dromero001.sqlgateway.application

import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.GatewayError
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.flatMap

/** The configured connections, found by name: a tool can reach no other database (ADR 5). */
class ConnectionDirectory(
    val profiles: List<ConnectionProfile>,
) {
    init {
        val duplicated = profiles.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicated.isEmpty()) { "connection names must be unique: ${duplicated.joinToString()}" }
    }

    fun find(name: String): Outcome<ConnectionProfile> =
        ConnectionName.parse(name).flatMap { parsed ->
            profiles.firstOrNull { it.name == parsed }?.let { Outcome.Success(it) }
                ?: Outcome.Failure(GatewayError.UnknownConnection(name, profiles.map { it.name.value }))
        }
}
