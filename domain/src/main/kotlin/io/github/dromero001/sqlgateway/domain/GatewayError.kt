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

    /** Something broke inside the server; the cause is on the audit log by its kind only. */
    data class Internal(
        val kind: String,
    ) : GatewayError {
        override val message = "Internal error ($kind); try a simpler or shorter statement."
    }

    data class DatabaseError(
        val engineMessage: String,
        val sqlState: String?,
    ) : GatewayError {
        override val message = if (sqlState == null) engineMessage else "$engineMessage (SQLState $sqlState)"

        /**
         * The error of a statement that reads masked columns. Engines quote the value they could not convert, so the
         * message is only kept when it is certain to name parts of the statement, never data.
         */
        fun withoutData(): DatabaseError =
            if (sqlState in statesWithoutData || messagesWithoutData.any { it.matches(engineMessage) }) {
                this
            } else {
                DatabaseError(
                    "the database refused the statement; its message is withheld because the statement reads masked " +
                        "columns and the message could quote their values",
                    sqlState,
                )
            }

        private companion object {
            /** Wrong syntax, unknown names, wrong grouping or unmatched types: they name parts of the statement. */
            val statesWithoutData =
                setOf("42601", "42703", "42P01", "42702", "42725", "42883", "42803", "42804", "42846", "3F000") +
                    setOf("42001", "42S02", "42S22", "42S03", "42S04", "90022")
            val messagesWithoutData =
                listOf(
                    Regex("""(\(conn=\d+\) )?You have an error in your SQL syntax; check the manual that .*"""),
                    Regex(
                        """\[SQLITE_ERROR] SQL error or missing database \(no such \w+: [\w.]+\)""",
                    ),
                    Regex("""Invalid (column|object) name '[\w.]+'\.( ClientConnectionId:[\w-]+)?"""),
                )
        }
    }
}
