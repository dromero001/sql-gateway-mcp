package io.github.dromero001.sqlgateway.domain

import java.time.Instant

/**
 * One line of the audit log: who asked what, when, and what came back — the row count, never the data. Statements
 * are recorded as sent; bind parameter values are not, only how many there were.
 */
data class AuditRecord(
    val time: Instant,
    val client: String,
    val tool: String,
    val connection: String?,
    val statement: String? = null,
    /** What a call without a statement asked about: `schema=crm table=customers`. */
    val target: String? = null,
    val parameterCount: Int = 0,
    val outcome: AuditOutcome,
    val rowCount: Int? = null,
    val truncated: Boolean = false,
    val elapsedMs: Long? = null,
    val detail: String? = null,
)

enum class AuditOutcome { OK, REFUSED, FAILED }
