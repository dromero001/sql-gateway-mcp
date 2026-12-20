package io.github.dromero001.sqlgateway.app.wiring

import io.github.dromero001.sqlgateway.adapters.audit.JsonLinesAuditLog
import io.github.dromero001.sqlgateway.adapters.jdbc.DriverLocator
import io.github.dromero001.sqlgateway.adapters.jdbc.JdbcConnectionSettings
import io.github.dromero001.sqlgateway.adapters.jdbc.JdbcGateway
import io.github.dromero001.sqlgateway.adapters.mcp.SqlGatewayServer
import io.github.dromero001.sqlgateway.adapters.secrets.EnvSecretResolver
import io.github.dromero001.sqlgateway.adapters.sqlparser.JSqlParserClassifier
import io.github.dromero001.sqlgateway.app.config.Configuration
import io.github.dromero001.sqlgateway.application.ConnectionDirectory
import io.github.dromero001.sqlgateway.application.UseCases
import io.github.dromero001.sqlgateway.application.port.DatabaseCatalog
import io.github.dromero001.sqlgateway.domain.ConnectionProfile
import io.github.dromero001.sqlgateway.domain.JdbcUrl
import io.github.dromero001.sqlgateway.domain.Masker
import java.security.SecureRandom
import java.time.Instant

/**
 * The composition root: the only place that knows every adapter. It turns the configuration into the JDBC gateway,
 * the use cases and the MCP server.
 */
class Wiring private constructor(
    val useCases: UseCases,
    val catalog: DatabaseCatalog,
    private val gateway: JdbcGateway,
) : AutoCloseable {
    fun server(version: String) = SqlGatewayServer(useCases, version)

    override fun close() = gateway.close()

    companion object {
        fun open(
            configuration: Configuration,
            environment: (String) -> String?,
        ): Wiring {
            val gateway =
                JdbcGateway(
                    configuration.connections.map {
                        JdbcConnectionSettings(
                            it.name,
                            it.url,
                            it.user,
                            it.password,
                            it.properties,
                        )
                    },
                    EnvSecretResolver(environment),
                    DriverLocator.withFolder(configuration.driversFolder),
                )
            val profiles =
                configuration.connections.map {
                    ConnectionProfile(it.name, it.engine, JdbcUrl.redacted(it.url), it.limits, it.masking)
                }
            val useCases =
                UseCases.create(
                    directory = ConnectionDirectory(profiles),
                    classifier = JSqlParserClassifier(),
                    catalog = gateway,
                    executor = gateway,
                    audit = JsonLinesAuditLog(configuration.auditFile),
                    clock = { Instant.now() },
                    // A new key on every run: hashes can be compared within a session, never looked up across runs.
                    masker = Masker(ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)),
                )
            return Wiring(useCases, gateway, gateway)
        }

        private const val KEY_BYTES = 32
    }
}
