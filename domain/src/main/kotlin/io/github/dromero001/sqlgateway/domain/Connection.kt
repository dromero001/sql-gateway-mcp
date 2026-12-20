package io.github.dromero001.sqlgateway.domain

/** A configured connection as the use cases see it: no credentials, only what governs its use. */
data class ConnectionProfile(
    val name: ConnectionName,
    val engine: Engine,
    /** The JDBC URL with any password removed ([JdbcUrl.redacted]). */
    val displayUrl: String,
    val limits: Limits,
    val masking: List<MaskingRule> = emptyList(),
)

/** What a live connection reports about itself and about the read-only layers that protect it (ADR 2). */
data class ConnectionStatus(
    val product: String,
    val version: String,
    /** How the second layer is applied on this engine, in words. */
    val readOnlyTransaction: String,
    val writeAccess: WriteAccess,
)

/** What the server could find out about the account's privileges: the third, and real, read-only layer. */
sealed interface WriteAccess {
    data class ReadOnly(
        val evidence: String,
    ) : WriteAccess

    data class CanWrite(
        val reasons: List<String>,
    ) : WriteAccess

    data class Unknown(
        val reason: String,
    ) : WriteAccess
}
