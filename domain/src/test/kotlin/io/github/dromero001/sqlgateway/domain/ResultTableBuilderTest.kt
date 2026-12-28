package io.github.dromero001.sqlgateway.domain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

class ResultTableBuilderTest {
    private val columns = listOf(ResultColumn("id", "INTEGER", numeric = true), ResultColumn("email", "VARCHAR"))
    private val masker = Masker(ByteArray(32))
    private val roomy = Limits(timeoutSeconds = 5, maxRows = 10, maxCellChars = 100, maxResponseChars = 10_000)

    private fun builder(
        limits: Limits = roomy,
        masks: List<Mask?> = listOf(null, null),
    ) = ResultTableBuilder(columns, masks, masker, limits)

    private fun ResultTableBuilder.table() =
        build(elapsedMs = 7).shouldBeInstanceOf<Outcome.Success<ResultTable>>().value

    @Test
    fun `rows are kept as read and the result says it is complete`() {
        val builder = builder()
        builder.add(listOf("1", "ana@example.com"))
        builder.add(listOf("2", null))

        val table = builder.table()
        table.columns shouldBe columns
        table.rows shouldBe listOf(listOf("1", "ana@example.com"), listOf("2", null))
        table.truncatedBy shouldBe emptySet()
        table.truncated shouldBe false
        table.elapsedMs shouldBe 7
        table.maskedColumns shouldBe emptyList()
    }

    @Test
    fun `a row beyond the maximum is not kept and the result says the row limit cut it`() {
        val builder = builder(roomy.copy(maxRows = 2))
        listOf("1", "2").forEach { builder.add(listOf(it, "x")) }
        builder.acceptsMore() shouldBe true
        builder.add(listOf("3", "x"))

        builder.acceptsMore() shouldBe false
        val table = builder.table()
        table.rows.size shouldBe 2
        table.truncatedBy shouldBe setOf(LimitHit.MAX_ROWS)
    }

    @Test
    fun `a long cell is cut and marked`() {
        val builder = builder(roomy.copy(maxCellChars = 5))
        builder.add(listOf("1", "ana@example.com"))

        val table = builder.table()
        table.rows.single()[1] shouldBe "ana@e…[+10 chars]"
        table.truncatedBy shouldBe setOf(LimitHit.MAX_CELL_CHARS)
    }

    @Test
    fun `masked columns are masked before being cut, and named in the result`() {
        val builder = builder(masks = listOf(null, Mask.Redact))
        builder.add(listOf("1", "ana@example.com"))
        builder.add(listOf("2", null))

        val table = builder.table()
        table.rows shouldBe listOf(listOf("1", "[masked]"), listOf("2", null))
        table.maskedColumns shouldBe listOf("email")
    }

    @Test
    fun `rows stop when the response would exceed its size, and the result says so`() {
        val builder = builder(roomy.copy(maxResponseChars = 60))
        repeat(5) { builder.add(listOf("$it", "a-twenty-char-value!")) }

        val table = builder.table()
        builder.acceptsMore() shouldBe false
        table.rows.size shouldBe 1
        table.truncatedBy shouldBe setOf(LimitHit.MAX_RESPONSE_CHARS)
    }

    @Test
    fun `a result whose first row does not fit is an error that says what to do`() {
        val builder = builder(roomy.copy(maxResponseChars = 10))
        builder.add(listOf("1", "a-twenty-char-value!"))

        builder
            .build(
                elapsedMs = 1,
            ).shouldBeInstanceOf<Outcome.Failure>()
            .error
            .shouldBeInstanceOf<GatewayError.TooLarge>()
    }

    @Test
    fun `there must be one mask slot per column`() {
        val wrong = runCatching { ResultTableBuilder(columns, listOf(null), masker, roomy) }
        wrong.isFailure shouldBe true
    }

    @Test
    fun `the size of a response is counted as it is written, with its escapes`() {
        val quotes = "\"".repeat(60)
        val plain = builder(roomy.copy(maxResponseChars = 130)).apply { add(listOf("1", "x".repeat(60))) }.table()
        plain.rows.size shouldBe 1

        val escaped = builder(roomy.copy(maxResponseChars = 130)).apply { add(listOf("1", quotes)) }
        escaped.acceptsMore() shouldBe false
    }
}
