package io.github.dromero001.sqlgateway.adapters.audit

import io.github.dromero001.sqlgateway.application.port.AuditLog
import io.github.dromero001.sqlgateway.domain.AuditRecord
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/**
 * The audit log as an append-only JSON Lines file: one object per call, written and flushed before the call's result
 * goes back, so that an unexpected query is on the record (ADR 6). It never holds result data, only row counts.
 */
class JsonLinesAuditLog(
    private val file: Path,
) : AuditLog {
    init {
        file.toAbsolutePath().parent?.let(Files::createDirectories)
    }

    override fun record(record: AuditRecord) {
        val line =
            buildJsonObject {
                put("time", JsonPrimitive(record.time.toString()))
                put("client", JsonPrimitive(record.client))
                put("tool", JsonPrimitive(record.tool))
                put("connection", JsonPrimitive(record.connection))
                put("statement", JsonPrimitive(record.statement?.take(MAX_STATEMENT_CHARS)))
                // A statement cut short must not pass for the whole one.
                record.statement?.length?.takeIf { it > MAX_STATEMENT_CHARS }?.let {
                    put("statementLength", JsonPrimitive(it))
                }
                record.target?.let { put("target", JsonPrimitive(it)) }
                put("parameterCount", JsonPrimitive(record.parameterCount))
                put("outcome", JsonPrimitive(record.outcome.name))
                put("rowCount", record.rowCount?.let(::JsonPrimitive) ?: JsonNull)
                put("truncated", JsonPrimitive(record.truncated))
                put("elapsedMs", record.elapsedMs?.let(::JsonPrimitive) ?: JsonNull)
                put("detail", JsonPrimitive(record.detail))
            }.toString() + "\n"
        synchronized(lock) {
            Files.newBufferedWriter(file, CREATE, WRITE, APPEND).use { it.write(line) }
        }
    }

    private companion object {
        const val MAX_STATEMENT_CHARS = 20_000

        /** One lock for every log in the process, so two logs on the same file cannot interleave either. */
        val lock = Any()
    }
}
