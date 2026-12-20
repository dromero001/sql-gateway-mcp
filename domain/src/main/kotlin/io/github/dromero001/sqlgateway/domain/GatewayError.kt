package io.github.dromero001.sqlgateway.domain

/**
 * Why a call did not return a result. Each kind tells the model what to do next: rephrase ([NotAllowed]), narrow the
 * query ([Timeout], [TooLarge]), pick a configured connection ([UnknownConnection]), fix the arguments
 * ([InvalidRequest]) or correct the SQL ([DatabaseError], with the engine's own message).
 */
sealed interface GatewayError {
    val message: String

    data class NotAllowed(
        val reason: String,
    ) : GatewayError {
        override val message = "Not allowed: $reason"
    }

    data class Timeout(
        val seconds: Int,
    ) : GatewayError {
        override val message =
            "The statement did not finish within $seconds seconds; narrow it with WHERE, LIMIT or aggregates."
    }

    data class TooLarge(
        val detail: String,
    ) : GatewayError {
        override val message = "The result is too large: $detail"
    }

    data class UnknownConnection(
        val name: String,
        val known: List<String>,
    ) : GatewayError {
        override val message = "Unknown connection '$name'. Configured connections: ${known.joinToString()}"
    }

    data class InvalidRequest(
        val reason: String,
    ) : GatewayError {
        override val message = "Invalid request: $reason"
    }

    data class DatabaseError(
        val engineMessage: String,
        val sqlState: String?,
    ) : GatewayError {
        override val message = if (sqlState == null) engineMessage else "$engineMessage (SQLState $sqlState)"
    }
}
