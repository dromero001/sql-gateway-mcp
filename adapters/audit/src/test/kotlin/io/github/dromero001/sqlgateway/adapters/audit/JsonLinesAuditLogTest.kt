// The statements below hold quotes and a line break on purpose: the log must escape them into one JSON line.
@file:Suppress("StringShouldBeRawString")

package io.github.dromero001.sqlgateway.adapters.audit

import io.github.dromero001.sqlgateway.domain.AuditOutcome
import io.github.dromero001.sqlgateway.domain.AuditRecord
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.io.path.readLines

class JsonLinesAuditLogTest {
    private val folder = Files.createTempDirectory("sql-gateway-audit")
    private val file = folder.resolve("logs").resolve("audit.jsonl")
    private val record =
        AuditRecord(
            time = Instant.parse("2026-12-19T10:00:00Z"),
            client = "claude-code",
            tool = "run_query",
            connection = "sales",
            statement = "SELECT \"line\nbreak\" FROM t",
            parameterCount = 2,
            outcome = AuditOutcome.OK,
            rowCount = 7,
            truncated = true,
            elapsedMs = 12,
        )

    @Test
    fun `each call is one JSON object on its own line, appended to the file`() {
        val log = JsonLinesAuditLog(file)
        log.record(record)
        log.record(record.copy(outcome = AuditOutcome.REFUSED, rowCount = null, detail = "NotAllowed"))

        val lines = file.readLines()
        lines.size shouldBe 2
        val first = Json.parseToJsonElement(lines[0]).jsonObject
        first["time"]?.jsonPrimitive?.content shouldBe "2026-12-19T10:00:00Z"
        first["client"]?.jsonPrimitive?.content shouldBe "claude-code"
        first["tool"]?.jsonPrimitive?.content shouldBe "run_query"
        first["connection"]?.jsonPrimitive?.content shouldBe "sales"
        first["statement"]?.jsonPrimitive?.content shouldBe "SELECT \"line\nbreak\" FROM t"
        first["parameterCount"]?.jsonPrimitive?.content shouldBe "2"
        first["outcome"]?.jsonPrimitive?.content shouldBe "OK"
        first["rowCount"]?.jsonPrimitive?.content shouldBe "7"
        first["truncated"]?.jsonPrimitive?.content shouldBe "true"
        first["elapsedMs"]?.jsonPrimitive?.content shouldBe "12"
        val second = Json.parseToJsonElement(lines[1]).jsonObject
        second["outcome"]?.jsonPrimitive?.content shouldBe "REFUSED"
        second["detail"]?.jsonPrimitive?.content shouldBe "NotAllowed"
        second["rowCount"] shouldBe JsonNull
    }

    @Test
    fun `a new log appends to what an earlier run wrote`() {
        JsonLinesAuditLog(file).record(record)
        JsonLinesAuditLog(file).record(record)

        file.readLines().size shouldBe 2
    }

    @Test
    fun `records from concurrent calls never interleave`() {
        val log = JsonLinesAuditLog(file)
        (1..8).map { thread { repeat(25) { log.record(record) } } }.forEach { it.join() }

        val lines = file.readLines()
        lines.size shouldBe 200
        lines.forEach {
            Json
                .parseToJsonElement(it)
                .jsonObject["tool"]
                ?.jsonPrimitive
                ?.content shouldBe "run_query"
        }
    }

    @Test
    fun `a statement cut short says how long it was`() {
        val log = JsonLinesAuditLog(file)
        log.record(record.copy(statement = "x".repeat(20_001)))
        log.record(record.copy(statement = null, target = "schema=crm table=customers"))

        val (cut, metadata) = file.readLines().map { Json.parseToJsonElement(it).jsonObject }
        cut["statementLength"]?.jsonPrimitive?.content shouldBe "20001"
        cut["statement"]?.jsonPrimitive?.content?.length shouldBe 20_000
        metadata["target"]?.jsonPrimitive?.content shouldBe "schema=crm table=customers"
        metadata["statementLength"] shouldBe null
    }
}
