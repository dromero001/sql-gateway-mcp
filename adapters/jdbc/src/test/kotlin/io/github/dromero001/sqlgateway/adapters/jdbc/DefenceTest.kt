package io.github.dromero001.sqlgateway.adapters.jdbc

import io.github.dromero001.sqlgateway.application.port.QueryRequest
import io.github.dromero001.sqlgateway.domain.ConnectionName
import io.github.dromero001.sqlgateway.domain.Limits
import io.github.dromero001.sqlgateway.domain.Masker
import io.github.dromero001.sqlgateway.domain.Outcome
import io.github.dromero001.sqlgateway.domain.ResultTable
import io.github.dromero001.sqlgateway.domain.ResultTableBuilder
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * The defence test (DESIGN, Quality; ADR 2): statements that write are sent straight to the JDBC adapter, as if they
 * had slipped past the classifier, with an account that CAN write. The read-only transaction must refuse them, and the
 * database must be exactly as it was: the same checksum of tables, columns and rows before and after. On SQL Server,
 * which has no read-only transaction, they may run, but the rollback must still leave nothing behind.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class DefenceTest {
    abstract val db: TestDatabase

    private val limits = Limits(timeoutSeconds = 10, maxRows = 10, maxCellChars = 100, maxResponseChars = 10_000)
    private val name = (ConnectionName.parse("test") as Outcome.Success).value

    @BeforeAll
    fun buildFixture() {
        db.reset()
    }

    @Test
    fun `the transaction the gateway opens is read-only on the server itself`() {
        val (probe, expected) = db.readOnlyProbe ?: return
        val outcome =
            db.gateway(db.admin).query(
                name,
                QueryRequest(probe, emptyList(), limits) { columns, _ ->
                    ResultTableBuilder(columns, columns.map { null }, Masker(ByteArray(32)), limits)
                },
            )
        withClue(outcome) {
            outcome.shouldBeInstanceOf<Outcome.Success<ResultTable>>().value.rows shouldBe listOf(listOf(expected))
        }
    }

    @Test
    fun `writes that bypass the classifier fail in the read-only transaction and change nothing`() {
        val gateway = db.gateway(db.admin)
        val before = db.checksum()

        val outcomes =
            db.hostileStatements.associateWith { sql ->
                gateway.query(
                    name,
                    QueryRequest(sql, emptyList(), limits) { columns, _ ->
                        ResultTableBuilder(columns, columns.map { null }, Masker(ByteArray(32)), limits)
                    },
                )
            }

        outcomes.forEach { (sql, outcome) -> println("${db.engine} | $sql -> $outcome") }
        if (db.readOnlyTransaction) {
            outcomes.forEach { (sql, outcome) -> withClue(sql) { outcome.shouldBeInstanceOf<Outcome.Failure>() } }
        }
        db.checksum() shouldBe before
    }
}
