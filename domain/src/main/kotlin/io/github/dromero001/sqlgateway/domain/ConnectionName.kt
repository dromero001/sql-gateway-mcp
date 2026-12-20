package io.github.dromero001.sqlgateway.domain

/**
 * The name of a configured connection: the only way a tool refers to a database (ADR 5). Restricted to letters,
 * digits, dashes and underscores so that it can never be mistaken for a path, a host or a JDBC URL.
 */
@JvmInline
value class ConnectionName private constructor(
    val value: String,
) {
    override fun toString() = value

    companion object {
        private val valid = Regex("[A-Za-z0-9_-]{1,64}")

        fun parse(candidate: String): Outcome<ConnectionName> =
            if (valid.matches(candidate)) {
                Outcome.Success(ConnectionName(candidate))
            } else {
                Outcome.Failure(
                    GatewayError.InvalidRequest(
                        "a connection name has 1 to 64 letters, digits, dashes or underscores",
                    ),
                )
            }
    }
}
